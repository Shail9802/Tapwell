package app.tapwell

import android.accounts.Account
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.Context
import android.os.Build
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.ClearTokenRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Scope
import com.google.android.gms.common.Scopes
import com.google.android.gms.tasks.Task
import java.io.IOException
import java.time.ZoneId
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.NoCredentialException

internal enum class DriveOperation { BACKUP, LIST }

internal data class BackupStatus(
    val busy: Boolean = false,
    val operation: String = "",
    val message: String? = null,
    val error: Boolean = false,
    val driveBackups: List<DriveBackupInfo>? = null
)

/**
 * Explicit backup and restore. Nothing here runs on its own: every Drive upload, download and restore starts
 * from a button, so changes on this phone are never pushed or pulled by surprise.
 */
internal class BackupCenter private constructor(private val context: Context) {
    private val store get() = Store.get(context)
    private val project = context.getString(R.string.google_cloud_project)
    private val prefs get() = context.getSharedPreferences("tapwell", Context.MODE_PRIVATE)
    private val mutex = Mutex()
    private val mutableStatus = MutableStateFlow(BackupStatus())
    val status = mutableStatus.asStateFlow()

    fun available() = GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context) ==
        com.google.android.gms.common.ConnectionResult.SUCCESS

    /** Turns off the automatic sync used before 3.3.0. Restored settings stay on the phone. */
    fun prepare() {
        val jobs = context.getSystemService(JobScheduler::class.java)
        jobs.cancel(EDIT_JOB)
        jobs.cancel(PERIODIC_JOB)
        if (store.portableSetup.connected()) store.portableSetup.disconnect()
    }

    fun lastDriveBackup(): Long = prefs.getLong("drive_backup_last", 0)

    fun user(): GoogleUser? = store.googleUser()?.takeIf { it.project == project }

    fun show(message: String, error: Boolean = false) {
        mutableStatus.value = mutableStatus.value.copy(busy = false, message = message, error = error)
    }

    fun clearMessage() {
        mutableStatus.value = mutableStatus.value.copy(message = null, error = false)
    }

    fun signingIn() {
        mutableStatus.value = BackupStatus(busy = true, operation = "Signing in…")
    }

    fun signedIn() {
        mutableStatus.value = BackupStatus()
    }

    fun signInFailed(error: Exception) {
        if (error is GetCredentialCancellationException) {
            mutableStatus.value = BackupStatus()
            return
        }
        show(when (error) {
            is NoCredentialException -> "Add a Google account in your phone’s account settings, then try signing in again."
            is IOException -> "Couldn’t reach Google. Check your connection and try again."
            is IllegalArgumentException, is java.security.GeneralSecurityException ->
                "Google’s sign-in response could not be verified. Try again and check the phone’s date and time."
            else -> "Google sign-in couldn’t finish. Update Google Play services and try again."
        }, error = true)
    }

    suspend fun signOut() {
        store.clearGoogleUser()
        GoogleSignIn.clear(context)
        mutableStatus.value = BackupStatus()
    }

    /** Asks Google for Drive app-folder access for the signed-in account; may need the user's consent screen. */
    suspend fun authorize(): AuthorizationResult {
        val user = user() ?: throw SignInNeeded()
        mutableStatus.value = mutableStatus.value.copy(busy = true, operation = "Connecting to Google Drive…", message = null)
        return requestAuthorization(user.email)
    }

    fun authorizationCancelled() {
        mutableStatus.value = mutableStatus.value.copy(busy = false)
    }

    fun authorizationFailed(error: Exception) {
        if (error is GetCredentialCancellationException) authorizationCancelled() else show(describe(error), error = true)
    }

    suspend fun run(operation: DriveOperation, result: AuthorizationResult) = execute(
        if (operation == DriveOperation.BACKUP) "Backing up to Google Drive…" else "Finding your backups…"
    ) {
        val drive = drive(result)
        when (operation) {
            DriveOperation.BACKUP -> {
                val file = createBackup()
                withContext(Dispatchers.IO) {
                    drive.uploadBackup("tapwell-backup-${file.created}.json", encodeBackup(file))
                    // Keep the ten newest backups.
                    drive.listBackups().drop(KEPT_BACKUPS).forEach { drive.delete(it.id) }
                }
                prefs.edit().putLong("drive_backup_last", file.created).apply()
                mutableStatus.value = mutableStatus.value.copy(message = "Backed up to Google Drive.", driveBackups = null)
            }
            DriveOperation.LIST -> {
                val backups = withContext(Dispatchers.IO) { drive.listBackups() }
                mutableStatus.value = mutableStatus.value.copy(
                    driveBackups = backups,
                    message = if (backups.isEmpty()) "No Google Drive backups yet." else null
                )
            }
        }
    }

    suspend fun download(info: DriveBackupInfo): BackupFile? {
        var file: BackupFile? = null
        execute("Downloading backup…") {
            val user = user() ?: throw SignInNeeded()
            val result = requestAuthorization(user.email)
            if (result.hasResolution()) throw SignInNeeded()
            val text = withContext(Dispatchers.IO) { drive(result).downloadBackup(info.id) }
            file = decodeBackup(text)
        }
        return file
    }

    private suspend fun drive(result: AuthorizationResult): DriveSetup {
        val user = user() ?: throw SignInNeeded()
        val token = result.accessToken?.takeIf { Scopes.DRIVE_APPFOLDER in result.grantedScopes } ?: throw SignInNeeded()
        val drive = DriveSetup(token)
        val account = try {
            withContext(Dispatchers.IO) { drive.account() }
        } catch (error: DriveSetupError) {
            if (error.status == 401) Identity.getAuthorizationClient(context)
                .clearToken(ClearTokenRequest.builder().setToken(token).build()).awaitResult()
            throw error
        }
        if (!account.email.equals(user.email, ignoreCase = true)) throw SignInNeeded()
        return drive
    }

    fun createBackup(): BackupFile = BackupFile(
        System.currentTimeMillis(),
        "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
        BuildConfig.VERSION_NAME,
        backupValues(prefs.all, context.getSharedPreferences("tapwell_sleep", Context.MODE_PRIVATE).all)
    )

    fun phoneValues(): Map<String, Any> = createBackup().values

    /** Writes a confirmed plan in one go, then lets reminders and widgets catch up. */
    fun restore(file: BackupFile, parts: Set<BackupPart>, mode: RestoreMode, choices: Map<String, ConflictChoice>): RestorePlan {
        val plan = planRestore(phoneValues(), file.values, parts, mode, choices, System.currentTimeMillis(), ZoneId.systemDefault())
        val before = store.habits()
        val main = prefs.edit()
        val sleep = context.getSharedPreferences("tapwell_sleep", Context.MODE_PRIVATE).edit()
        for ((name, value) in plan.edits) {
            val (edit, key) = if (name.startsWith(SLEEP_PREFIX)) sleep to name.removePrefix(SLEEP_PREFIX) else main to name
            when (value) {
                null -> edit.remove(key)
                is String -> edit.putString(key, value)
                is Int -> edit.putInt(key, value)
                is Long -> edit.putLong(key, value)
                is Boolean -> edit.putBoolean(key, value)
                is Float -> edit.putFloat(key, value)
                is Set<*> -> edit.putStringSet(key, value.filterIsInstance<String>().toSet())
            }
        }
        main.commit()
        sleep.commit()
        val retained = store.habits().mapTo(mutableSetOf()) { it.id }
        before.filter { it.id !in retained }.forEach { Reminders.cancel(context, it) }
        Reminders.reconcile(context)
        TapwellWidgets.scheduleUpdate(context)
        return plan
    }

    private suspend fun requestAuthorization(email: String): AuthorizationResult {
        val request = AuthorizationRequest.builder()
            .setRequestedScopes(scopes)
            .setOptOutIncludingGrantedScopes(true)
        request.setAccount(Account(email, "com.google"))
        return Identity.getAuthorizationClient(context).authorize(request.build()).awaitResult()
    }

    private suspend fun execute(operation: String, action: suspend () -> Unit): Boolean = mutex.withLock {
        mutableStatus.value = mutableStatus.value.copy(busy = true, operation = operation, message = null, error = false)
        try {
            action()
            mutableStatus.value = mutableStatus.value.copy(busy = false)
            true
        } catch (cancelled: CancellationException) {
            mutableStatus.value = mutableStatus.value.copy(busy = false)
            throw cancelled
        } catch (error: Exception) {
            show(describe(error), error = true)
            false
        }
    }

    companion object {
        private val scopes = listOf(Scope(Scopes.DRIVE_APPFOLDER))
        private const val KEPT_BACKUPS = 10
        private var instance: BackupCenter? = null

        fun get(context: Context): BackupCenter = instance ?: BackupCenter(context.applicationContext).also { instance = it }

        private fun describe(error: Exception) = when {
            error is SignInNeeded -> "Allow Google Drive access for your signed-in account to continue."
            error is NoCredentialException -> "Add a Google account in your phone’s account settings, then try signing in again."
            error is ApiException && error.statusCode == CommonStatusCodes.DEVELOPER_ERROR ->
                "Google sign-in is not configured for this Tapwell build. Contact the developer."
            error is DriveSetupError && error.status == 403 ->
                "Google denied access. Check that Drive API is enabled and that your account can use this OAuth app."
            error is DriveSetupError && error.status == 401 -> "Google Drive authorization expired. Try again."
            error is IOException -> "Couldn’t connect to Google. Check your connection and try again."
            error is ApiException -> "Google sign-in couldn’t finish (code ${error.statusCode})."
            error is IllegalArgumentException || error is org.json.JSONException ->
                error.message?.takeIf { it.endsWith(".") } ?: "This backup couldn’t be read."
            else -> "Something went wrong. Try again."
        }
    }
}

internal class SignInNeeded : Exception()

private const val EDIT_JOB = 0x545701
private const val PERIODIC_JOB = 0x545702

internal fun syncForGoogleUser(saved: SavedSync?, user: GoogleUser?, project: String): SavedSync? =
    saved?.takeIf { user != null && user.project == project && it.project == project &&
        it.account.email.equals(user.email, ignoreCase = true) }

/** Kept so jobs scheduled by older versions resolve; automatic sync no longer runs. */
class SetupSyncJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        getSystemService(JobScheduler::class.java).cancel(params.jobId)
        return false
    }

    override fun onStopJob(params: JobParameters): Boolean = false
}

internal suspend fun <T> Task<T>.awaitResult(): T = suspendCancellableCoroutine { result ->
    addOnCompleteListener { task ->
        when {
            task.isCanceled -> result.cancel()
            task.isSuccessful -> result.resume(task.result)
            else -> result.resumeWithException(task.exception ?: IllegalStateException("Google request failed"))
        }
    }
}
