package app.gamenative.ui.screen.linux

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import app.gamenative.R
import app.gamenative.linux.LinuxBackend
import app.gamenative.linux.LinuxDesktopSessions
import app.gamenative.linux.LinuxDistro
import app.gamenative.linux.LinuxDistroCatalog
import app.gamenative.linux.LinuxDistros
import app.gamenative.linux.LinuxGuestIdentity
import app.gamenative.linux.LinuxRootfs
import app.gamenative.linux.LinuxSessions
import app.gamenative.linux.LinuxVtConsoles
import app.gamenative.platform.PlatformCapabilities
import app.gamenative.service.LinuxVtService
import app.gamenative.ui.theme.PluviaTheme
import app.gamenative.ui.util.automationIds
import app.gamenative.ui.util.pluviaTopSafeAreaPadding
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber

/**
 * Installs and removes Linux distros, picks the desktop the session window opens, and assigns
 * distros to the Ctrl+Alt+F4 to F6 consoles.
 *
 * The consoles section is only there on Bass OS, where the platform grants GameNative the
 * consoles ([PlatformCapabilities.Snapshot.linuxVt]); everything else works on any install.
 */
@Composable
fun LinuxDistrosScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val running by DistroWork.running.collectAsState()
    val failure by DistroWork.failure.collectAsState()
    // Bumped when work finishes, so every "is it installed" below is asked again.
    val version by DistroWork.version.collectAsState()
    var confirmRemove by remember { mutableStateOf<LinuxDistro?>(null) }
    var confirmReset by remember { mutableStateOf<LinuxDistro?>(null) }
    var editing by remember { mutableStateOf(false) }
    val sessions by LinuxSessions.sessions.collectAsState()
    val consoles by LinuxVtService.consoles.collectAsState()

    confirmReset?.let { distro ->
        AlertDialog(
            onDismissRequest = { confirmReset = null },
            title = { Text(stringResource(R.string.linux_distro_reset_title, distro.displayName)) },
            text = { Text(stringResource(R.string.linux_distro_reset_message, distro.displayName)) },
            confirmButton = {
                TextButton(
                    modifier = Modifier.automationIds().testTag("dialog_confirm"),
                    onClick = {
                        confirmReset = null
                        DistroWork.run(context, distro.id) { LinuxDistros.reset(context, distro.id, it) }
                    },
                ) { Text(stringResource(R.string.linux_distro_reset)) }
            },
            dismissButton = {
                TextButton(
                    modifier = Modifier.automationIds().testTag("dialog_cancel"),
                    onClick = { confirmReset = null },
                ) { Text(stringResource(R.string.cancel)) }
            },
        )
    }

    confirmRemove?.let { distro ->
        AlertDialog(
            onDismissRequest = { confirmRemove = null },
            title = { Text(stringResource(R.string.linux_distro_remove_title, distro.displayName)) },
            text = { Text(stringResource(R.string.linux_distro_remove_message, distro.displayName)) },
            confirmButton = {
                TextButton(
                    modifier = Modifier.automationIds().testTag("dialog_confirm"),
                    onClick = {
                        confirmRemove = null
                        DistroWork.run(context, distro.id) {
                            if (distro.id == LinuxDistroCatalog.UBUNTU) LinuxSessions.stopAll(context)
                            LinuxDistros.uninstall(context, distro.id)
                            Result.success(Unit)
                        }
                    },
                ) { Text(stringResource(R.string.linux_distro_remove)) }
            },
            dismissButton = {
                TextButton(
                    modifier = Modifier.automationIds().testTag("dialog_cancel"),
                    onClick = { confirmRemove = null },
                ) { Text(stringResource(R.string.cancel)) }
            },
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .pluviaTopSafeAreaPadding()
            .automationIds()
            .testTag("linux_distros_screen"),
    ) {
        Header(onBack, editing = editing, onEdit = { editing = !editing })

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(bottom = 24.dp),
        ) {
            failure?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp).testTag("work_failure"),
                )
            }

            LinuxRunningSection()

            Section(R.string.linux_distros_section, R.string.linux_distros_section_hint)
            val defaultId = remember(version) { LinuxDistros.defaultId(context) }
            LinuxDistroCatalog.all.forEach { distro ->
                val installed = remember(version, distro.id) { LinuxDistros.isInstalled(context, distro.id) }
                DistroRow(
                    distro = distro,
                    installed = installed,
                    isDefault = installed && distro.id == defaultId,
                    work = running?.takeIf { it.key == distro.id },
                    busy = running != null,
                    onInstall = { DistroWork.run(context, distro.id) { LinuxDistros.install(context, distro.id, it) } },
                    onRemove = { confirmRemove = distro },
                    onMakeDefault = {
                        LinuxDistros.setDefault(context, distro.id)
                        DistroWork.bump()
                    },
                    editing = editing,
                    running = sessions.any { it.distroId == distro.id } || consoles.any { it.distroId == distro.id },
                    onStop = {
                        LinuxSessions.stopDistro(context, distro.id)
                        consoles.filter { it.distroId == distro.id }.forEach { LinuxVtService.restartConsole(context, it.vt) }
                    },
                    onReset = { confirmReset = distro },
                )
            }

            Divider()
            BackendSection(version = version)
            IdentitySection(version = version)
            DesktopSection(version = version, work = running, onWork = { key, block -> DistroWork.run(context, key, block) })

            Divider()
            ConsolesSection(version = version)
        }
    }
}

@Composable
private fun DistroRow(
    distro: LinuxDistro,
    installed: Boolean,
    isDefault: Boolean,
    work: DistroWork.State?,
    busy: Boolean,
    onInstall: () -> Unit,
    onRemove: () -> Unit,
    onMakeDefault: () -> Unit,
    editing: Boolean,
    /** Whether any session or console shell runs in it. */
    running: Boolean,
    onStop: () -> Unit,
    onReset: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp).testTag("distro_${distro.id}")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = distro.displayName,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onBackground,
                )
                val status = when {
                    isDefault -> stringResource(R.string.linux_distro_default)
                    installed -> stringResource(R.string.linux_distro_installed)
                    else -> stringResource(R.string.linux_distro_size, distro.release, distro.downloadMb, distro.installedMb)
                }
                Text(
                    text = if (installed) "${distro.release} · $status" else status,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (isDefault) PluviaTheme.colors.accentCyan else PluviaTheme.colors.textMuted,
                )
                if (!distro.supported) {
                    Text(
                        text = stringResource(R.string.linux_distro_experimental),
                        style = MaterialTheme.typography.bodySmall,
                        color = PluviaTheme.colors.textMuted,
                    )
                }
            }
            if (installed && editing) {
                TextButton(
                    modifier = Modifier.testTag("distro_stop_${distro.id}"),
                    enabled = running,
                    onClick = onStop,
                ) { Text(stringResource(R.string.linux_distro_stop)) }
                OutlinedButton(
                    modifier = Modifier.padding(end = 8.dp).testTag("distro_reset_${distro.id}"),
                    enabled = !busy,
                    onClick = onReset,
                ) { Text(stringResource(R.string.linux_distro_reset)) }
            }
            if (installed) {
                if (!isDefault && distro.supported && !editing) {
                    TextButton(
                        modifier = Modifier.testTag("distro_default_${distro.id}"),
                        enabled = !busy,
                        onClick = onMakeDefault,
                    ) {
                        Text(stringResource(R.string.linux_distro_make_default))
                    }
                }
                OutlinedButton(
                    modifier = Modifier.testTag("distro_remove_${distro.id}"),
                    enabled = !busy,
                    onClick = onRemove,
                ) {
                    Text(stringResource(R.string.linux_distro_remove))
                }
            } else {
                Button(
                    modifier = Modifier.testTag("distro_install_${distro.id}"),
                    enabled = !busy && LinuxRootfs.isSupported(),
                    onClick = onInstall,
                ) {
                    Text(stringResource(R.string.linux_distro_install))
                }
            }
        }
        work?.let { Progress(it) }
    }
}

@Composable
private fun BackendSection(version: Int) {
    val context = LocalContext.current
    val hostnsOk = remember(version) { LinuxBackend.isHostnsAvailable() }
    var backend by remember(version) { mutableStateOf(LinuxBackend.current(context)) }
    Section(R.string.linux_backend_section, R.string.linux_backend_section_hint)
    val choices = buildList {
        add(stringResource(R.string.linux_backend_proot) to LinuxBackend.PROOT)
        if (hostnsOk) {
            add(stringResource(R.string.linux_backend_hostns) to LinuxBackend.HOSTNS)
        }
    }
    LabeledChoice(
        label = stringResource(R.string.linux_backend_label),
        value = when (backend) {
            LinuxBackend.PROOT -> stringResource(R.string.linux_backend_proot)
            LinuxBackend.HOSTNS -> stringResource(R.string.linux_backend_hostns)
        },
        choices = choices,
        tag = "linux_backend",
        onChoose = {
            backend = it
            LinuxBackend.set(context, it)
        },
    )
    if (!hostnsOk) {
        Text(
            text = stringResource(R.string.linux_backend_hostns_unavailable),
            style = MaterialTheme.typography.bodySmall,
            color = PluviaTheme.colors.textMuted,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
        )
    }
}

@Composable
private fun IdentitySection(version: Int) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val installed = remember(version) { LinuxDistros.installed(context) }
    Section(R.string.linux_identity_section, R.string.linux_identity_section_hint)
    if (installed.isEmpty()) {
        Text(
            text = stringResource(R.string.linux_identity_no_distro),
            style = MaterialTheme.typography.bodySmall,
            color = PluviaTheme.colors.textMuted,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
        )
        return
    }
    var distroId by remember(version, installed) {
        mutableStateOf(
            LinuxDistros.defaultId(context).takeIf { id -> installed.any { it.id == id } }
                ?: installed.first().id,
        )
    }
    var showDialog by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    if (installed.size > 1) {
        LabeledChoice(
            label = stringResource(R.string.linux_identity_distro),
            value = installed.first { it.id == distroId }.displayName,
            choices = installed.map { it.displayName to it.id },
            tag = "linux_identity_distro",
            onChoose = { distroId = it },
        )
    }

    OutlinedButton(
        onClick = { showDialog = true },
        enabled = !busy,
        modifier = Modifier
            .padding(horizontal = 20.dp, vertical = 8.dp)
            .testTag("linux_identity_set_password"),
    ) {
        Text(stringResource(R.string.linux_identity_set_root_password))
    }
    status?.let {
        Text(
            text = it,
            style = MaterialTheme.typography.bodySmall,
            color = PluviaTheme.colors.textMuted,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 2.dp).testTag("linux_identity_status"),
        )
    }

    if (showDialog) {
        RootPasswordDialog(
            busy = busy,
            onDismiss = { if (!busy) showDialog = false },
            onApply = { password ->
                busy = true
                status = null
                scope.launch {
                    val result = withContext(Dispatchers.IO) {
                        LinuxGuestIdentity.setRootPassword(context, distroId, password)
                    }
                    busy = false
                    showDialog = false
                    status = result.fold(
                        onSuccess = { context.getString(R.string.linux_identity_success) },
                        onFailure = {
                            context.getString(
                                R.string.linux_identity_failed,
                                it.message ?: it.javaClass.simpleName,
                            )
                        },
                    )
                }
            },
        )
    }
}

@Composable
private fun RootPasswordDialog(
    busy: Boolean,
    onDismiss: () -> Unit,
    onApply: (String) -> Unit,
) {
    var password by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var visible by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val emptyMsg = stringResource(R.string.linux_identity_empty)
    val mismatchMsg = stringResource(R.string.linux_identity_mismatch)
    val transform = if (visible) VisualTransformation.None else PasswordVisualTransformation()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.linux_identity_set_root_password)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it; error = null },
                    label = { Text(stringResource(R.string.linux_identity_password)) },
                    singleLine = true,
                    visualTransformation = transform,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    trailingIcon = {
                        IconButton(onClick = { visible = !visible }) {
                            Icon(
                                imageVector = if (visible) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                                contentDescription = null,
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth().testTag("linux_identity_password"),
                    enabled = !busy,
                )
                OutlinedTextField(
                    value = confirm,
                    onValueChange = { confirm = it; error = null },
                    label = { Text(stringResource(R.string.linux_identity_password_confirm)) },
                    singleLine = true,
                    visualTransformation = transform,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth().testTag("linux_identity_password_confirm"),
                    enabled = !busy,
                )
                error?.let {
                    Text(
                        text = it,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                modifier = Modifier.testTag("dialog_confirm"),
                enabled = !busy,
                onClick = {
                    when {
                        password.isEmpty() -> error = emptyMsg
                        password != confirm -> error = mismatchMsg
                        else -> onApply(password)
                    }
                },
            ) { Text(stringResource(R.string.linux_identity_apply)) }
        },
        dismissButton = {
            TextButton(
                modifier = Modifier.testTag("dialog_cancel"),
                enabled = !busy,
                onClick = onDismiss,
            ) { Text(stringResource(R.string.cancel)) }
        },
    )
}

@Composable
private fun DesktopSection(
    version: Int,
    work: DistroWork.State?,
    onWork: (String, suspend ((LinuxRootfs.Progress) -> Unit) -> Result<Unit>) -> Unit,
) {
    val context = LocalContext.current
    Section(R.string.linux_desktop_section, R.string.linux_desktop_section_hint)

    val installed = remember(version) { LinuxDistros.integrated(context) }
    if (installed.isEmpty()) return
    var distroId by remember(version) { mutableStateOf(LinuxDesktopSessions.desktopDistro(context)) }
    // Bumped after install/remove so the picker rereads xsessions.
    var catalog by remember(version, distroId) { mutableStateOf(0) }
    val entries = remember(version, distroId, catalog) {
        LinuxDesktopSessions.installedEntries(context, distroId)
    }
    var entry by remember(version, distroId, catalog) {
        mutableStateOf(LinuxDesktopSessions.selectedEntry(context, distroId))
    }
    val installable = remember(version, distroId, catalog) {
        LinuxDesktopSessions.Session.entries.filter {
            it != LinuxDesktopSessions.Session.OPENBOX &&
                !LinuxDesktopSessions.isInstalled(context, distroId, it)
        }
    }
    var pack by remember(version, distroId) {
        mutableStateOf<LinuxDesktopSessions.Session?>(null)
    }
    val chosenPack = pack?.takeIf { it in installable } ?: installable.firstOrNull()

    LabeledChoice(
        label = stringResource(R.string.linux_desktop_distro),
        value = LinuxDistroCatalog.nameOf(distroId),
        choices = installed.map { it.displayName to it.id },
        tag = "desktop_distro",
        onChoose = {
            distroId = it
            LinuxDesktopSessions.setDesktopDistro(context, it)
        },
    )
    if (entries.isNotEmpty()) {
        LabeledChoice(
            label = stringResource(R.string.linux_desktop_session),
            value = entry.displayName,
            choices = entries.map { it.displayName to it },
            tag = "desktop_session",
            onChoose = {
                entry = it
                LinuxDesktopSessions.selectEntry(context, distroId, it.id)
            },
        )
    }

    var atBoot by remember(version) { mutableStateOf(LinuxDesktopSessions.atBoot(context)) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(
                text = stringResource(R.string.linux_desktop_at_boot),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onBackground,
            )
            Text(
                text = stringResource(R.string.linux_desktop_at_boot_summary),
                style = MaterialTheme.typography.bodySmall,
                color = PluviaTheme.colors.textMuted,
            )
        }
        Switch(
            modifier = Modifier.testTag("desktop_at_boot"),
            checked = atBoot,
            onCheckedChange = {
                atBoot = it
                LinuxDesktopSessions.setAtBoot(context, it)
            },
        )
    }

    // One-tap packs for desktops that are not in xsessions yet; Openbox stays with Ubuntu's
    // graphical session and is not offered as a removable install.
    if (chosenPack != null) {
        LabeledChoice(
            label = stringResource(R.string.linux_desktop_session_install_pack),
            value = chosenPack.displayName,
            choices = installable.map { it.displayName to it },
            tag = "desktop_session_pack",
            onChoose = { pack = it },
        )
        val key = "session:$distroId:${chosenPack.id}"
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.End,
        ) {
            val distro = distroId
            val toInstall = chosenPack
            Button(
                modifier = Modifier.testTag("desktop_session_install"),
                enabled = work == null,
                onClick = {
                    onWork(key) { progress ->
                        LinuxDesktopSessions.install(context, distro, toInstall, progress)
                            .onSuccess {
                                val next = LinuxDesktopSessions.entryAfterInstall(context, distro, toInstall)
                                if (next != null) {
                                    LinuxDesktopSessions.selectEntry(context, distro, next.id)
                                } else {
                                    LinuxDesktopSessions.select(context, distro, toInstall)
                                }
                                catalog++
                            }
                    }
                },
            ) { Text(stringResource(R.string.linux_desktop_session_install, chosenPack.displayName)) }
        }
        work?.takeIf { it.key == key }?.let {
            Box(modifier = Modifier.padding(horizontal = 20.dp)) { Progress(it) }
        }
    }

    // Remove the install pack matching the selected session (never Ubuntu Openbox).
    val removable = remember(version, distroId, catalog, entry) {
        LinuxDesktopSessions.matchingPack(entry)
            ?.takeIf {
                it != LinuxDesktopSessions.Session.OPENBOX &&
                    LinuxDesktopSessions.isInstalled(context, distroId, it)
            }
    }
    removable?.let { chosen ->
        val key = "session:$distroId:${chosen.id}:remove"
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.End,
        ) {
            val distro = distroId
            OutlinedButton(
                modifier = Modifier.testTag("desktop_session_remove"),
                enabled = work == null,
                onClick = {
                    onWork(key) {
                        LinuxDesktopSessions.remove(context, distro, chosen)
                            .onSuccess { catalog++ }
                    }
                },
            ) { Text(stringResource(R.string.linux_desktop_session_remove, chosen.displayName)) }
        }
        work?.takeIf { it.key == key }?.let {
            Box(modifier = Modifier.padding(horizontal = 20.dp)) { Progress(it) }
        }
    }
}

@Composable
private fun ConsolesSection(version: Int) {
    val context = LocalContext.current
    Section(R.string.linux_vt_section, R.string.linux_vt_section_hint)

    if (!PlatformCapabilities.get(context).linuxVt) {
        Text(
            text = stringResource(R.string.linux_vt_unavailable),
            style = MaterialTheme.typography.bodyMedium,
            color = PluviaTheme.colors.textMuted,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
        )
        return
    }

    val installed = remember(version) { LinuxDistros.integrated(context) }
    // Bumped on every change so the rows reread what was saved.
    var edits by remember { mutableStateOf(0) }
    val off = stringResource(R.string.linux_vt_off)
    val defaultShell = stringResource(R.string.linux_vt_shell_default)

    fun save(vt: Int, assignment: LinuxVtConsoles.Assignment?) {
        LinuxVtConsoles.set(context, vt, assignment)
        LinuxVtService.reloadIfSupported(context)
        edits++
    }

    for (vt in LinuxVtConsoles.CONSOLES) {
        val assignment = remember(version, edits, vt) { LinuxVtConsoles.get(context, vt) }
        val rootfs = assignment?.let { LinuxDistros.installedRootfs(context, it.distroId) }
        Column(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
            Text(
                text = stringResource(R.string.linux_vt_console, vt),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.padding(horizontal = 20.dp),
            )
            LabeledChoice(
                label = stringResource(R.string.linux_desktop_distro),
                value = assignment?.let { LinuxDistroCatalog.nameOf(it.distroId) } ?: off,
                choices = listOf(off to null) + installed.map { it.displayName to it.id },
                tag = "vt${vt}_distro",
                onChoose = { id -> save(vt, id?.let { LinuxVtConsoles.Assignment(distroId = it) }) },
            )
            if (assignment != null && rootfs != null) {
                val shells = remember(rootfs) { LinuxDistros.shells(rootfs) }
                LabeledChoice(
                    label = stringResource(R.string.terminal_shell),
                    value = assignment.shell ?: defaultShell,
                    choices = listOf(defaultShell to null) + shells.map { it to it },
                    tag = "vt${vt}_shell",
                    onChoose = { save(vt, assignment.copy(shell = it)) },
                )
                val users = remember(rootfs) { LinuxVtConsoles.users(rootfs) }
                if (users.size > 1) {
                    LabeledChoice(
                        label = stringResource(R.string.linux_vt_user),
                        value = assignment.user,
                        choices = users.map { it to it },
                        tag = "vt${vt}_user",
                        onChoose = { save(vt, assignment.copy(user = it)) },
                    )
                }
            }
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.End,
    ) {
        OutlinedButton(modifier = Modifier.testTag("vt_use_on_all"), onClick = {
            val first = LinuxVtConsoles.get(context, LinuxVtConsoles.CONSOLES.first)
            for (vt in LinuxVtConsoles.CONSOLES) LinuxVtConsoles.set(context, vt, first)
            LinuxVtService.reloadIfSupported(context)
            edits++
        }) { Text(stringResource(R.string.linux_vt_use_on_all)) }
    }
}

/** [tag] names the button (`<tag>`) and each menu entry (`<tag>_item_<index>`) for automation. */
@Composable
private fun <T> LabeledChoice(
    label: String,
    value: String,
    choices: List<Pair<String, T>>,
    tag: String,
    onChoose: (T) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = PluviaTheme.colors.textMuted,
            modifier = Modifier.weight(1f),
        )
        Box {
            TextButton(modifier = Modifier.testTag(tag), onClick = { expanded = true }) { Text(value) }
            DropdownMenu(
                modifier = Modifier.automationIds(),
                expanded = expanded,
                onDismissRequest = { expanded = false },
            ) {
                choices.forEachIndexed { index, (name, choice) ->
                    DropdownMenuItem(
                        modifier = Modifier.testTag("${tag}_item_$index"),
                        text = { Text(name) },
                        onClick = {
                            expanded = false
                            onChoose(choice)
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun Progress(state: DistroWork.State) {
    val fraction = state.progress?.fraction ?: -1f
    Column(modifier = Modifier.fillMaxWidth().padding(top = 8.dp).testTag("work_progress")) {
        if (fraction >= 0f) {
            LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
        } else {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
        state.progress?.message?.let {
            Text(
                text = it,
                style = MaterialTheme.typography.bodySmall,
                color = PluviaTheme.colors.textMuted,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

@Composable
private fun Section(title: Int, hint: Int) {
    Column(modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 4.dp)) {
        Text(
            text = stringResource(title),
            style = MaterialTheme.typography.titleSmall,
            color = PluviaTheme.colors.accentCyan,
        )
        Text(
            text = stringResource(hint),
            style = MaterialTheme.typography.bodySmall,
            color = PluviaTheme.colors.textMuted,
            modifier = Modifier.padding(top = 2.dp),
        )
    }
}

@Composable
private fun Divider() {
    HorizontalDivider(
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f),
        modifier = Modifier.padding(top = 12.dp),
    )
}

@Composable
private fun Header(onBack: () -> Unit, editing: Boolean, onEdit: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack, modifier = Modifier.size(44.dp)) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                contentDescription = stringResource(R.string.back),
                tint = Color.White.copy(alpha = 0.8f),
            )
        }
        Text(
            text = stringResource(R.string.linux_distros_title),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.weight(1f).padding(start = 8.dp),
        )
        if (editing) {
            TextButton(onClick = onEdit, modifier = Modifier.testTag("distros_edit")) {
                Text(stringResource(R.string.linux_apps_edit_done))
            }
        } else {
            IconButton(onClick = onEdit, modifier = Modifier.size(44.dp).testTag("distros_edit")) {
                Icon(
                    imageVector = Icons.Filled.Edit,
                    contentDescription = stringResource(R.string.linux_apps_edit),
                    tint = Color.White.copy(alpha = 0.8f),
                )
            }
        }
    }
}

/**
 * The one install or removal in flight. Process-scoped rather than the screen's, so leaving the
 * screen does not abandon a download halfway, and coming back shows it still going.
 */
private object DistroWork {
    data class State(val key: String, val progress: LinuxRootfs.Progress?)

    val running = MutableStateFlow<State?>(null)
    val failure = MutableStateFlow<String?>(null)
    val version = MutableStateFlow(0)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun bump() {
        version.value++
    }

    fun run(
        context: android.content.Context,
        key: String,
        block: suspend ((LinuxRootfs.Progress) -> Unit) -> Result<Unit>,
    ) {
        if (running.value != null) return
        val app = context.applicationContext
        running.value = State(key, null)
        failure.value = null
        scope.launch {
            val result = runCatching { block { progress -> running.value = State(key, progress) } }
                .getOrElse { Result.failure(it) }
            result.onFailure {
                Timber.e(it, "[LinuxDistrosScreen]: %s failed", key)
                val name = LinuxDistroCatalog.byId(key)?.displayName ?: key.substringAfterLast(':')
                failure.value = app.getString(R.string.linux_distro_failed, name, it.message ?: it.toString())
            }
            running.value = null
            bump()
        }
    }
}
