package com.newoether.agora.sandbox

import android.content.Context
import android.os.Build
import android.os.Environment
import com.newoether.agora.R
import com.newoether.agora.data.repository.SettingsRepository
import com.newoether.agora.util.ShellFileEdit
import com.newoether.agora.util.ShellFileEditResult
import com.newoether.agora.util.ShellFileReadResult
import com.newoether.agora.util.ShellGrepOptions
import com.newoether.agora.util.ShellGrepResult
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class ProotSandboxManager internal constructor(
    private val context: Context,
    private val settings: SettingsRepository,
    private val rootfsInstaller: ProotRootfsInstaller,
) : SandboxManager {
    constructor(context: Context, settings: SettingsRepository) : this(context, settings, ProotRootfsInstaller())
    // One authority serializes rootfs selection, commands and filesystem/package mutations.
    private val mutationMutex = Mutex()
    private val operationLock = Any()
    private var resetting = false
    private var sandboxScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val selectionFile = File(context.filesDir, "sandbox-distribution")
    private val _distribution = MutableStateFlow(readDistribution())
    override val distribution: StateFlow<SandboxDistribution> = _distribution.asStateFlow()
    private val _terminalOutput = MutableStateFlow("")
    override val terminalOutput = _terminalOutput.asStateFlow()
    private val _isBusy = MutableStateFlow(false)
    override val isBusy = _isBusy.asStateFlow()
    private val _isInstallingRootfs = MutableStateFlow(false)
    override val isInstallingRootfs = _isInstallingRootfs.asStateFlow()
    private val _downloadProgress = MutableStateFlow<Float?>(null)
    override val downloadProgress = _downloadProgress.asStateFlow()
    private val _rootfsPhase = MutableStateFlow<RootfsInstallPhase?>(null)
    override val rootfsPhase = _rootfsPhase.asStateFlow()
    private val _packageList = MutableStateFlow<List<SandboxManager.PackageInfo>>(emptyList())
    override val packageList = _packageList.asStateFlow()
    private val snackbarMessages = Channel<String>(Channel.UNLIMITED)
    override val snackbarMessage = snackbarMessages.receiveAsFlow()
    override var pendingPkgName = ""
    override var lastError: String? = null

    private val homeMountDir = File(context.filesDir, "sandbox-home")
    private val homeMountPath = "/home/agora"
    private val sharedStorageMountPath = "/mnt/shared"
    private fun rootfs(distribution: SandboxDistribution = _distribution.value) =
        File(context.filesDir, "${distribution.id}-rootfs")

    private fun resolver(distribution: SandboxDistribution = _distribution.value) = SandboxPathResolver(
        rootfs(distribution), homeMountDir, homeMountPath, sharedStorageMountPath, ::sharedStorageHostDir,
    )

    private fun runner(distribution: SandboxDistribution = _distribution.value) =
        ProotProcessRunner(context, rootfs(distribution), homeMountDir, ::sharedStorageHostDir)

    private val projectPty by lazy { ProjectPty(context) }

    private val shellJobs by lazy {
        SandboxJobStore(
            File(context.filesDir, "sandbox-jobs"), mutationMutex,
            processBuilder = { command, workdir ->
                check(prepareAvailability()) { lastError ?: "Sandbox not installed" }
                runner().builder(command, workdir)
            },
            projectRunner = { run, started, output ->
                check(prepareAvailability()) { "Install Linux in the F-Droid sandbox settings" }
                val workspace = com.newoether.agora.developer.DeveloperWorkspace(context.noBackupFilesDir, run.project)
                workspace.whileGitWrites {
                    val root = workspace.linuxDirectory()
                    val build = { cmd: String -> runner().builder(cmd, homeMountPath, root) }
                    if (run.pty) projectPty.execute(run, build, started, output)
                    else SandboxProcessRunner.execute(build(run.command), run.timeoutMs, started, output)
                }
            },
            recoverProcess = { identity -> runner().interruptOrphan(identity) },
        )
    }

    private fun readDistribution(): SandboxDistribution {
        if (!selectionFile.isFile) return SandboxDistribution.ALPINE
        val id = selectionFile.readText(Charsets.UTF_8).trim()
        return SandboxDistribution.entries.firstOrNull { it.id == id }
            ?: error("Unknown sandbox distribution: $id")
    }

    override suspend fun selectDistribution(distribution: SandboxDistribution): Boolean = withContext(Dispatchers.IO) {
        if (distribution == _distribution.value) return@withContext true
        try {
            shellJobs.whileIdle {
                check(mutationMutex.tryLock()) { "Sandbox files are in use" }
                try {
                    synchronized(operationLock) {
                        check(!resetting && !_isBusy.value && !_isInstallingRootfs.value) { "Sandbox operation is in progress" }
                        val temporary = File(context.filesDir, "sandbox-distribution.tmp")
                        try {
                            FileOutputStream(temporary).use { output ->
                                output.write(distribution.id.toByteArray(Charsets.UTF_8))
                                output.fd.sync()
                            }
                            Files.move(temporary.toPath(), selectionFile.toPath(),
                                StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                        } finally {
                            temporary.delete()
                        }
                        _packageList.value = emptyList()
                        _terminalOutput.value = ""
                        pendingPkgName = ""
                        lastError = null
                        _distribution.value = distribution
                    }
                } finally {
                    mutationMutex.unlock()
                }
            }
            true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            lastError = if (error is IllegalStateException) {
                context.getString(R.string.sandbox_distribution_busy)
            } else error.message
            false
        }
    }

    private fun shellExists(distribution: SandboxDistribution): Boolean =
        runCatching { resolver(distribution).resolvePath("/bin/sh").isFile }.getOrDefault(false)

    private fun linkerExists(distribution: SandboxDistribution, pathsResolver: SandboxPathResolver = resolver(distribution)): Boolean {
        val paths = if (distribution.usesApt) {
            listOf("/lib/ld-linux-aarch64.so.1", "/lib/aarch64-linux-gnu/ld-linux-aarch64.so.1",
                "/usr/lib/aarch64-linux-gnu/ld-linux-aarch64.so.1")
        } else listOf("/lib/ld-musl-aarch64.so.1", "/usr/lib/ld-musl-aarch64.so.1")
        return paths.any { runCatching { pathsResolver.resolvePath(it).isFile }.getOrDefault(false) }
    }

    private fun ensureShell(): Boolean {
        val selected = _distribution.value
        if (shellExists(selected)) return true
        if (selected != SandboxDistribution.ALPINE) return false
        return try {
            val paths = resolver(selected)
            val busybox = paths.resolvePath("/bin/busybox")
            if (!busybox.isFile) return false
            val sh = File(rootfs(selected), "bin/sh")
            sh.delete()
            busybox.copyTo(sh)
            sh.setExecutable(true)
            true
        } catch (_: Exception) { false }
    }

    override fun isAvailableSync(): Boolean {
        val selected = _distribution.value
        return rootfs(selected).isDirectory && shellExists(selected) && linkerExists(selected)
    }

    override suspend fun isAvailable(): Boolean = withContext(Dispatchers.IO) {
        shellJobs.recover()
        // A status refresh must not overwrite the failure from the action it observes.
        mutationMutex.withLock { prepareAvailability(recordError = false) }
    }

    /** Caller holds the mutation boundary, including these small legacy repair writes. */
    private fun prepareAvailability(recordError: Boolean = true): Boolean {
        fun unavailable(message: String): Boolean {
            if (recordError) lastError = message
            return false
        }

        if (!rootfs().isDirectory) return unavailable("Sandbox rootfs not installed")
        if (!ensureShell()) return unavailable("/bin/sh missing")
        if (!linkerExists(_distribution.value)) return unavailable("Sandbox dynamic linker missing")
        resolver().ensureSandboxMountTargets()
        // A rootfs installed before the guest repositories moved to plain HTTP keeps failing TLS
        // verification, so apt never fetches an index and every install says "unable to locate".
        ProotRootfsInstaller().usePlainHttpRepositories(rootfs())
        if (_distribution.value.usesApt) {
            // A rootfs installed before certificates were seeded would keep failing apt TLS checks.
            AndroidSystemCertificates.installIfMissing(rootfs())
            aptPackages().prepare()
        } else AlpinePackageMetadataStore(rootfs()).ensurePackageMetadata()
        val passwd = resolver().resolvePath("/etc/passwd")
        if (passwd.isFile) {
            val content = passwd.readText()
            val updated = content.replace(Regex("^(root:[^:]*:0:0:[^:]*:)/root(:)", RegexOption.MULTILINE),
                "$1/home/agora$2")
            if (updated != content) passwd.writeText(updated)
        }
        return true
    }

    override suspend fun install(): Boolean = install(notifyFailure = false)

    private suspend fun install(notifyFailure: Boolean): Boolean = withContext(Dispatchers.IO) {
        shellJobs.recover()
        mutationMutex.withLock {
            val selected = _distribution.value
            val destination = rootfs(selected)
            val staging = File(context.filesDir, "${selected.id}-rootfs.installing")
            lastError = null
            try {
                if (destination.exists()) {
                    check(isAvailableSync()) { "Existing sandbox is incomplete; reset this distribution before reinstalling" }
                    return@withLock true
                }
                deleteSandboxTree(staging)
                check(staging.mkdirs()) { "Cannot create sandbox staging directory" }
                rootfsInstaller.install(selected, settings.sandboxMirror.value, staging,
                    phase = { _rootfsPhase.value = it },
                    progress = { _downloadProgress.value = it },
                    output = { _terminalOutput.value += it })
                _rootfsPhase.value = RootfsInstallPhase.VALIDATING
                val paths = SandboxPathResolver(staging, homeMountDir, homeMountPath,
                    sharedStorageMountPath, ::sharedStorageHostDir)
                check(paths.resolvePath("/bin/sh").isFile) { "Installed sandbox has no shell" }
                _terminalOutput.value += "Shell verified: /bin/sh\n"
                check(linkerExists(selected, paths)) { "Installed sandbox has no dynamic linker" }
                _terminalOutput.value += "Dynamic linker verified.\n"
                paths.ensureSandboxMountTargets()
                currentCoroutineContext().ensureActive()
                Files.move(staging.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE)
                true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val message = error.message ?: error.javaClass.simpleName
                lastError = message
                _terminalOutput.value += "Installation failed: $message\n"
                if (notifyFailure) emitSnackbar(context.getString(R.string.sandbox_snackbar_error, message))
                false
            } finally {
                try {
                    withContext(NonCancellable) { deleteSandboxTree(staging) }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    _terminalOutput.value += "Cannot remove rootfs staging directory: ${error.message}\n"
                }
            }
        }
    }

    override fun installRootfs() {
        launchOperation(installing = true) {
            _terminalOutput.value = ""
            _downloadProgress.value = null
            _rootfsPhase.value = RootfsInstallPhase.DOWNLOADING
            _packageList.value = emptyList()
            if (install(notifyFailure = true)) refreshPackageList()
        }
    }

    private fun launchOperation(installing: Boolean = false, action: suspend () -> Unit) {
        synchronized(operationLock) {
            if (resetting || _isBusy.value || _isInstallingRootfs.value) return
            _isBusy.value = true
            _isInstallingRootfs.value = installing
            sandboxScope.launch(start = CoroutineStart.DEFAULT) {
                try {
                    action()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    val message = error.message ?: error.javaClass.simpleName
                    lastError = message
                    _terminalOutput.value += "Error: $message\n"
                    emitSnackbar(context.getString(R.string.sandbox_snackbar_error, message))
                } finally {
                    synchronized(operationLock) {
                        _isBusy.value = false
                        _isInstallingRootfs.value = false
                        _downloadProgress.value = null
                        _rootfsPhase.value = null
                    }
                }
            }
        }
    }

    override fun installPackage(name: String) = launchOperation {
        _terminalOutput.value = ""
        val ok = apkInstall(name) { _terminalOutput.value += "$it\n" }
        refreshPackageList()
        _terminalOutput.value += if (ok) "✓ Done\n" else "✗ Failed\n"
        emitSnackbar(context.getString(if (ok) R.string.sandbox_snackbar_installed
            else R.string.sandbox_snackbar_install_failed, name))
    }

    override fun removePackage(name: String) = launchOperation {
        _terminalOutput.value = ""
        val ok = apkDelete(name)
        refreshPackageList()
        emitSnackbar(context.getString(if (ok) R.string.sandbox_snackbar_removed
            else R.string.sandbox_snackbar_remove_failed, name))
    }

    override fun upgradePackages() = launchOperation {
        _terminalOutput.value = ""
        val upgraded = apkUpgrade { _terminalOutput.value += "$it\n" }
        refreshPackageList()
        emitSnackbar(when {
            lastError != null -> context.getString(R.string.sandbox_snackbar_upgrade_failed)
            upgraded > 0 -> context.getString(R.string.sandbox_snackbar_upgrade_done, upgraded)
            else -> context.getString(R.string.sandbox_snackbar_upgrade_none)
        })
    }

    override suspend fun applyMirror(mirror: SandboxMirror): Boolean = withContext(Dispatchers.IO) {
        shellJobs.recover()
        mutationMutex.withLock {
            if (!prepareAvailability()) return@withLock false
            try {
                rootfsInstaller.configurePackageSources(
                    _distribution.value, rootfs(), mirror,
                )
                lastError = null
                true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                lastError = error.message ?: error.javaClass.simpleName
                false
            }
        }
    }

    private fun emitSnackbar(message: String) = check(snackbarMessages.trySend(message).isSuccess)

    override suspend fun refreshPackageList() = withContext(Dispatchers.IO) {
        shellJobs.recover()
        mutationMutex.withLock {
            _packageList.value = if (prepareAvailability(recordError = false)) readPackages() else emptyList()
        }
    }

    override fun getSandboxHomeDir(): File = homeMountDir
    override fun resolveHostFile(path: String): File = resolver().resolvePath(path)
    override fun resolveHostFile(path: String, distribution: SandboxDistribution): File =
        resolver(distribution).resolvePath(path)

    override suspend fun reset(): Boolean = shellJobs.reset {
        val previous = synchronized(operationLock) {
            resetting = true
            _isBusy.value = true
            sandboxScope.also { it.cancel() }
        }
        previous.coroutineContext[Job]?.join()
        synchronized(operationLock) { _isBusy.value = true }
        mutationMutex.withLock {
            try {
                deleteSandboxTree(rootfs())
                _terminalOutput.value = ""
                _packageList.value = emptyList()
                lastError = null
                emitSnackbar(context.getString(R.string.sandbox_snackbar_reset))
                true
            } catch (error: Exception) {
                lastError = error.message
                emitSnackbar(context.getString(R.string.sandbox_snackbar_reset_failed))
                false
            } finally {
                synchronized(operationLock) {
                    sandboxScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
                    resetting = false
                    _isBusy.value = false
                    _isInstallingRootfs.value = false
                    _rootfsPhase.value = null
                    _downloadProgress.value = null
                }
            }
        }
    }

    private suspend fun executeRaw(command: String, workdir: String = homeMountPath,
        timeoutMs: Int = 30000,
        onOutput: ((String) -> Unit)? = null,
    ): SandboxManager.SandboxResult {
        return try {
            SandboxProcessRunner.execute(runner().builder(command, workdir), timeoutMs, onOutput = onOutput)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            SandboxManager.SandboxResult("", error.message ?: "proot failed", -1)
        }
    }

    override suspend fun projectGitStep(projectId: String, stage: File, clone: Boolean, script: String): Unit =
        withContext(Dispatchers.IO) {
            val workspace = com.newoether.agora.developer.DeveloperWorkspace(context.noBackupFilesDir, projectId)
            com.newoether.agora.developer.requireProjectGitStage(context.noBackupFilesDir, projectId, stage)
            shellJobs.recover()
            mutationMutex.withLock {
                check(prepareAvailability()) { "Linux is unavailable" }
                com.newoether.agora.developer.requireProjectGitStage(context.noBackupFilesDir, projectId, stage)
                val dir = if (clone) File(stage, "checkout").also { check(it.mkdir()) } else workspace.linuxDirectory()
                val result = SandboxProcessRunner.execute(runner().builder(script, homeMountPath, dir, stage), 120000)
                check(result.exitCode == 0) {
                    when (result.exitCode) {
                        41 -> "Local origin differs from the connected repository"
                        42 -> "Switch to the approved local branch first"
                        43 -> "Local HEAD changed after approval"
                        44 -> "Working tree has local changes"
                        45 -> "History cannot be fast-forwarded"
                        else -> "Local Git failed (exit ${result.exitCode}); inspect git status before retrying"
                    }
                }
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                if (clone) {
                    workspace.publishClone(dir)
                    // Verify in a new guest process after the actual directory move.
                    val verify = """
                        set -eu
                        export GIT_CONFIG_GLOBAL=/dev/null GIT_CONFIG_NOSYSTEM=1 GIT_NO_REPLACE_OBJECTS=1
                        git -c core.hooksPath=/dev/null -c core.fsmonitor=false cat-file -e 'HEAD^{commit}'
                        git -c core.hooksPath=/dev/null -c core.fsmonitor=false fsck --full --no-dangling
                        dirty=$(git -c core.hooksPath=/dev/null -c core.fsmonitor=false status --porcelain --untracked-files=all --ignore-submodules=none)
                        test -z "${'
                    """.trimIndent()
                    val published = SandboxProcessRunner.execute(
                        runner().builder(verify, homeMountPath, workspace.linuxDirectory()), 120000)
                    check(published.exitCode == 0) { "Clone files retained, but published Git verification failed (exit ${published.exitCode})" }
                }
            }
        }

    override suspend fun executeProjectCommand(
        projectId: String, command: String, onOutput: ((String) -> Unit)?,
    ): SandboxManager.SandboxResult = withContext(Dispatchers.IO) {
        val trusted = requireNotNull(com.newoether.agora.developer.projectLinuxCommand(command))
        val root = com.newoether.agora.developer.DeveloperWorkspace(context.noBackupFilesDir, projectId).linuxDirectory()
        shellJobs.recover()
        mutationMutex.withLock {
            check(prepareAvailability()) { "Install Linux in Agora sandbox settings first." }
            SandboxProcessRunner.execute(runner().builder(trusted, homeMountPath, root), 30000, onOutput = onOutput)
        }
    }

    override suspend fun executeProjectShell(
        projectId: String, command: String, timeoutMs: Int, onOutput: ((String) -> Unit)?,
    ): SandboxManager.SandboxResult = withContext(Dispatchers.IO) {
        com.newoether.agora.developer.validateProjectShell(command, timeoutMs)
        val root = com.newoether.agora.developer.DeveloperWorkspace(context.noBackupFilesDir, projectId).linuxDirectory()
        shellJobs.recover()
        mutationMutex.withLock {
            check(prepareAvailability()) { "Install Linux in Agora sandbox settings first." }
            SandboxProcessRunner.execute(runner().builder(command, homeMountPath, root), timeoutMs, onOutput = onOutput)
        }
    }

    override suspend fun startProjectJob(project: String, command: String, timeoutMs: Int, agent: Boolean, pty: Boolean) =
        withContext(Dispatchers.IO) {
            require(com.newoether.agora.developer.isDeveloperProject(project))
            check(isAvailableSync()) { "Install Linux in the F-Droid sandbox settings" }
            require(!agent || !pty) { "Interactive input is reserved for the user" }
            validateTerminalRequest(command, timeoutMs)
            shellJobs.start(command, homeMountPath, timeoutMs, "", project, agent, pty)
        }
    override suspend fun projectJobs(project: String, offset: Int, limit: Int, agentOnly: Boolean) = shellJobs.list(offset, limit, project, agentOnly)
    override suspend fun projectJob(project: String, job: String, agentOnly: Boolean) =
        org.json.JSONObject(shellJobs.get(job, project, agentOnly)).put("pty_ready", projectPty.ready(project, job)).toString()
    override suspend fun projectJobOutput(project: String, job: String, offset: Long, limit: Int, agentOnly: Boolean) =
        shellJobs.readProjectOutput(project, job, offset, limit, agentOnly)
    override suspend fun writeProjectPty(project: String, job: String, text: String) = projectPty.input(project, job, text)
    override suspend fun resizeProjectPty(project: String, job: String, rows: Int, cols: Int) =
        projectPty.resize(project, job, rows, cols)
    override suspend fun stopProjectJob(project: String, job: String, agent: Boolean) = shellJobs.stop(job, project, agent)

    override suspend fun startJob(command: String, workdir: String, timeoutMs: Int, description: String): String {
        check(isAvailableSync()) { "Sandbox not installed" }
        return shellJobs.start(command, workdir, timeoutMs, description)
    }
    override suspend fun listJobs(offset: Int, limit: Int): String = shellJobs.list(offset, limit)
    override suspend fun getJob(jobId: String): String = shellJobs.get(jobId)
    override suspend fun stopJob(jobId: String): String = shellJobs.stop(jobId)
    override suspend fun acknowledgeJob(jobId: String): String = shellJobs.acknowledge(jobId)

    override suspend fun executeCommand(command: String, workdir: String, timeoutMs: Int): SandboxManager.SandboxResult =
        withContext(Dispatchers.IO) {
            shellJobs.recover()
            mutationMutex.withLock {
                if (!prepareAvailability()) return@withLock SandboxManager.SandboxResult("", "Sandbox not installed", -1)
                executeRaw(command, workdir.ifBlank { homeMountPath }, timeoutMs)
            }
        }

    override suspend fun fileRead(path: String, offset: Long, limit: Long): ShellFileReadResult =
        resolver().fileRead(path, offset, limit)

    override suspend fun fileWrite(path: String, content: String, expectedSha256: String): String? {
        shellJobs.recover()
        return mutationMutex.withLock {
            resolver().fileWrite(path, content, expectedSha256)
        }
    }

    override suspend fun fileGlob(pattern: String, basePath: String, depth: Int?): Pair<List<String>, Boolean> =
        resolver().fileGlob(pattern, basePath, homeMountPath, depth)

    override suspend fun fileGrep(pattern: String, basePath: String, fileGlob: String,
        options: ShellGrepOptions): Result<ShellGrepResult> =
        resolver().fileGrep(pattern, basePath, homeMountPath, fileGlob, options)

    override suspend fun fileEdit(path: String, edits: List<ShellFileEdit>, expectedSha256: String): ShellFileEditResult {
        shellJobs.recover()
        return mutationMutex.withLock { resolver().fileEdit(path, edits, expectedSha256) }
    }

    private fun alpinePackages() = ProotAlpinePackages(
        rootfs(), context.filesDir, settings.sandboxMirror.value,
    ) { command, timeout, onOutput ->
        executeRaw(command, timeoutMs = timeout, onOutput = onOutput)
    }
    private fun aptPackages() = ProotAptPackages(rootfs()) { command, timeout, onOutput ->
        executeRaw(command, timeoutMs = timeout, onOutput = onOutput)
    }
    private fun readPackages(): List<SandboxManager.PackageInfo> =
        if (_distribution.value.usesApt) aptPackages().list() else alpinePackages().list()

    override suspend fun apkList(): List<SandboxManager.PackageInfo> = withContext(Dispatchers.IO) {
        shellJobs.recover()
        mutationMutex.withLock { if (prepareAvailability()) readPackages() else emptyList() }
    }

    override suspend fun apkInstall(packageName: String, onProgress: (String) -> Unit): Boolean = withContext(Dispatchers.IO) {
        shellJobs.recover()
        mutationMutex.withLock {
            if (!prepareAvailability()) return@withLock false
            if (_distribution.value.usesApt) aptPackages().let {
                it.install(packageName, onProgress).also { _ -> lastError = it.lastError }
            } else alpinePackages().let {
                it.install(packageName, onProgress).also { _ -> lastError = it.lastError }
            }
        }
    }

    override suspend fun apkDelete(packageName: String): Boolean = withContext(Dispatchers.IO) {
        shellJobs.recover()
        mutationMutex.withLock {
            if (!prepareAvailability()) return@withLock false
            val output: (String) -> Unit = { _terminalOutput.value += "$it\n" }
            if (_distribution.value.usesApt) aptPackages().let {
                it.remove(packageName, output).also { _ -> lastError = it.lastError }
            } else alpinePackages().let {
                it.remove(packageName, output).also { _ -> lastError = it.lastError }
            }
        }
    }

    override suspend fun apkUpgrade(onProgress: (String) -> Unit): Int = withContext(Dispatchers.IO) {
        shellJobs.recover()
        mutationMutex.withLock {
            if (!prepareAvailability()) return@withLock 0
            if (_distribution.value.usesApt) aptPackages().let {
                it.upgrade(onProgress).also { _ -> lastError = it.lastError }
            } else alpinePackages().let {
                it.upgrade(onProgress).also { _ -> lastError = it.lastError }
            }
        }
    }

    override suspend fun getDiskUsageMB(): Long = withContext(Dispatchers.IO) {
        sandboxPrivateUsageBytes(rootfs(), homeMountDir) / (1024 * 1024)
    }

    private fun sharedStorageHostDir(): File? {
        if (!settings.sandboxSharedStorageEnabled.value) return null
        val granted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) Environment.isExternalStorageManager()
        else context.checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED &&
            context.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        if (!granted) return null
        return Environment.getExternalStorageDirectory()?.canonicalFile?.takeIf { it.isDirectory && it.canRead() }
    }
}
}dirty"
                    """.trimIndent()
                    val published = SandboxProcessRunner.execute(
                        runner().builder(verify, homeMountPath, workspace.linuxDirectory()), 120000)
                    check(published.exitCode == 0) { "Clone files retained, but published Git verification failed (exit ${published.exitCode})" }
                }
            }
        }

    override suspend fun executeProjectCommand(
        projectId: String, command: String, onOutput: ((String) -> Unit)?,
    ): SandboxManager.SandboxResult = withContext(Dispatchers.IO) {
        val trusted = requireNotNull(com.newoether.agora.developer.projectLinuxCommand(command))
        val root = com.newoether.agora.developer.DeveloperWorkspace(context.noBackupFilesDir, projectId).linuxDirectory()
        shellJobs.recover()
        mutationMutex.withLock {
            check(prepareAvailability()) { "Install Linux in Agora sandbox settings first." }
            SandboxProcessRunner.execute(runner().builder(trusted, homeMountPath, root), 30000, onOutput = onOutput)
        }
    }

    override suspend fun executeProjectShell(
        projectId: String, command: String, timeoutMs: Int, onOutput: ((String) -> Unit)?,
    ): SandboxManager.SandboxResult = withContext(Dispatchers.IO) {
        com.newoether.agora.developer.validateProjectShell(command, timeoutMs)
        val root = com.newoether.agora.developer.DeveloperWorkspace(context.noBackupFilesDir, projectId).linuxDirectory()
        shellJobs.recover()
        mutationMutex.withLock {
            check(prepareAvailability()) { "Install Linux in Agora sandbox settings first." }
            SandboxProcessRunner.execute(runner().builder(command, homeMountPath, root), timeoutMs, onOutput = onOutput)
        }
    }

    override suspend fun startProjectJob(project: String, command: String, timeoutMs: Int, agent: Boolean, pty: Boolean) =
        withContext(Dispatchers.IO) {
            require(com.newoether.agora.developer.isDeveloperProject(project))
            check(isAvailableSync()) { "Install Linux in the F-Droid sandbox settings" }
            require(!agent || !pty) { "Interactive input is reserved for the user" }
            validateTerminalRequest(command, timeoutMs)
            shellJobs.start(command, homeMountPath, timeoutMs, "", project, agent, pty)
        }
    override suspend fun projectJobs(project: String, offset: Int, limit: Int, agentOnly: Boolean) = shellJobs.list(offset, limit, project, agentOnly)
    override suspend fun projectJob(project: String, job: String, agentOnly: Boolean) =
        org.json.JSONObject(shellJobs.get(job, project, agentOnly)).put("pty_ready", projectPty.ready(project, job)).toString()
    override suspend fun projectJobOutput(project: String, job: String, offset: Long, limit: Int, agentOnly: Boolean) =
        shellJobs.readProjectOutput(project, job, offset, limit, agentOnly)
    override suspend fun writeProjectPty(project: String, job: String, text: String) = projectPty.input(project, job, text)
    override suspend fun resizeProjectPty(project: String, job: String, rows: Int, cols: Int) =
        projectPty.resize(project, job, rows, cols)
    override suspend fun stopProjectJob(project: String, job: String, agent: Boolean) = shellJobs.stop(job, project, agent)

    override suspend fun startJob(command: String, workdir: String, timeoutMs: Int, description: String): String {
        check(isAvailableSync()) { "Sandbox not installed" }
        return shellJobs.start(command, workdir, timeoutMs, description)
    }
    override suspend fun listJobs(offset: Int, limit: Int): String = shellJobs.list(offset, limit)
    override suspend fun getJob(jobId: String): String = shellJobs.get(jobId)
    override suspend fun stopJob(jobId: String): String = shellJobs.stop(jobId)
    override suspend fun acknowledgeJob(jobId: String): String = shellJobs.acknowledge(jobId)

    override suspend fun executeCommand(command: String, workdir: String, timeoutMs: Int): SandboxManager.SandboxResult =
        withContext(Dispatchers.IO) {
            shellJobs.recover()
            mutationMutex.withLock {
                if (!prepareAvailability()) return@withLock SandboxManager.SandboxResult("", "Sandbox not installed", -1)
                executeRaw(command, workdir.ifBlank { homeMountPath }, timeoutMs)
            }
        }

    override suspend fun fileRead(path: String, offset: Long, limit: Long): ShellFileReadResult =
        resolver().fileRead(path, offset, limit)

    override suspend fun fileWrite(path: String, content: String, expectedSha256: String): String? {
        shellJobs.recover()
        return mutationMutex.withLock {
            resolver().fileWrite(path, content, expectedSha256)
        }
    }

    override suspend fun fileGlob(pattern: String, basePath: String, depth: Int?): Pair<List<String>, Boolean> =
        resolver().fileGlob(pattern, basePath, homeMountPath, depth)

    override suspend fun fileGrep(pattern: String, basePath: String, fileGlob: String,
        options: ShellGrepOptions): Result<ShellGrepResult> =
        resolver().fileGrep(pattern, basePath, homeMountPath, fileGlob, options)

    override suspend fun fileEdit(path: String, edits: List<ShellFileEdit>, expectedSha256: String): ShellFileEditResult {
        shellJobs.recover()
        return mutationMutex.withLock { resolver().fileEdit(path, edits, expectedSha256) }
    }

    private fun alpinePackages() = ProotAlpinePackages(
        rootfs(), context.filesDir, settings.sandboxMirror.value,
    ) { command, timeout, onOutput ->
        executeRaw(command, timeoutMs = timeout, onOutput = onOutput)
    }
    private fun aptPackages() = ProotAptPackages(rootfs()) { command, timeout, onOutput ->
        executeRaw(command, timeoutMs = timeout, onOutput = onOutput)
    }
    private fun readPackages(): List<SandboxManager.PackageInfo> =
        if (_distribution.value.usesApt) aptPackages().list() else alpinePackages().list()

    override suspend fun apkList(): List<SandboxManager.PackageInfo> = withContext(Dispatchers.IO) {
        shellJobs.recover()
        mutationMutex.withLock { if (prepareAvailability()) readPackages() else emptyList() }
    }

    override suspend fun apkInstall(packageName: String, onProgress: (String) -> Unit): Boolean = withContext(Dispatchers.IO) {
        shellJobs.recover()
        mutationMutex.withLock {
            if (!prepareAvailability()) return@withLock false
            if (_distribution.value.usesApt) aptPackages().let {
                it.install(packageName, onProgress).also { _ -> lastError = it.lastError }
            } else alpinePackages().let {
                it.install(packageName, onProgress).also { _ -> lastError = it.lastError }
            }
        }
    }

    override suspend fun apkDelete(packageName: String): Boolean = withContext(Dispatchers.IO) {
        shellJobs.recover()
        mutationMutex.withLock {
            if (!prepareAvailability()) return@withLock false
            val output: (String) -> Unit = { _terminalOutput.value += "$it\n" }
            if (_distribution.value.usesApt) aptPackages().let {
                it.remove(packageName, output).also { _ -> lastError = it.lastError }
            } else alpinePackages().let {
                it.remove(packageName, output).also { _ -> lastError = it.lastError }
            }
        }
    }

    override suspend fun apkUpgrade(onProgress: (String) -> Unit): Int = withContext(Dispatchers.IO) {
        shellJobs.recover()
        mutationMutex.withLock {
            if (!prepareAvailability()) return@withLock 0
            if (_distribution.value.usesApt) aptPackages().let {
                it.upgrade(onProgress).also { _ -> lastError = it.lastError }
            } else alpinePackages().let {
                it.upgrade(onProgress).also { _ -> lastError = it.lastError }
            }
        }
    }

    override suspend fun getDiskUsageMB(): Long = withContext(Dispatchers.IO) {
        sandboxPrivateUsageBytes(rootfs(), homeMountDir) / (1024 * 1024)
    }

    private fun sharedStorageHostDir(): File? {
        if (!settings.sandboxSharedStorageEnabled.value) return null
        val granted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) Environment.isExternalStorageManager()
        else context.checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED &&
            context.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        if (!granted) return null
        return Environment.getExternalStorageDirectory()?.canonicalFile?.takeIf { it.isDirectory && it.canRead() }
    }
}
