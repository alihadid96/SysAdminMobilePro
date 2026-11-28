package com.sysadminpro.mobile.feature.security

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.sysadminpro.mobile.core.db.AppDatabase
import com.sysadminpro.mobile.core.db.AssessmentEntity
import com.sysadminpro.mobile.core.db.AssetEntity
import com.sysadminpro.mobile.core.db.ConnectionEntity
import com.sysadminpro.mobile.core.db.FindingEntity
import com.sysadminpro.mobile.core.db.FindingStatus
import com.sysadminpro.mobile.core.db.Severity
import com.sysadminpro.mobile.core.security.VaultLockedException
import com.sysadminpro.mobile.core.security.VaultRepository
import com.sysadminpro.mobile.core.util.ActivityLogger
import com.sysadminpro.mobile.feature.ssh.NeedsPasswordException
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import javax.inject.Inject

@HiltViewModel
class SecurityViewModel @Inject constructor(
    private val db: AppDatabase,
    private val engine: SecurityEngine,
    private val vault: VaultRepository,
    private val activity: ActivityLogger,
) : ViewModel() {
    private val json = Json { ignoreUnknownKeys = true }
    val assets = db.assets().observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val findings = db.findings().observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val assessments = db.assessments().observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val connections = db.connections().observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val folders = db.folders().observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val busy = MutableStateFlow(false)
    val message = MutableStateFlow<String?>(null)
    val progress = MutableStateFlow<AuditProgress?>(null)
    val needPasswordFor = MutableStateFlow<ConnectionEntity?>(null)
    val lastAssessmentIds = MutableStateFlow<List<Long>>(emptyList())
    val cve = MutableStateFlow<NvdCve?>(null)

    fun saveAsset(a: AssetEntity) = viewModelScope.launch {
        if (a.id == 0L) db.assets().insert(a) else db.assets().update(a)
        if (a.authorized) activity.log("SECURITY_ASSESSMENT", "Asset ${a.hostname} authorized for assessment (${a.authorizationRef})", folderId = a.folderId, server = a.hostname)
    }
    fun deleteAsset(a: AssetEntity) = viewModelScope.launch { db.assets().delete(a.id) }

    fun runRemote(c: ConnectionEntity, types: List<String>, password: String? = null): kotlinx.coroutines.Job = viewModelScope.launch {
        busy.value = true; message.value = null
        try {
            val ids = engine.runRemote(c, types, password)
            lastAssessmentIds.value = ids
            message.value = "Completed ${ids.size} assessment(s) on ${c.host}"
        } catch (e: NeedsPasswordException) {
            needPasswordFor.value = c
        } catch (e: VaultLockedException) {
            if (vault.unlock()) { busy.value = false; runRemote(c, types, password); return@launch } else message.value = "Vault is locked"
        } catch (e: Exception) {
            message.value = e.message ?: e.javaClass.simpleName
        } finally { busy.value = false }
    }

    fun runNetwork(types: List<String>, target: String, port: Int?, folderId: Long?) = viewModelScope.launch {
        busy.value = true; message.value = null
        val ids = mutableListOf<Long>()
        val errors = mutableListOf<String>()
        for (t in types) {
            try { ids += engine.runNetwork(t, target, if (t == AssessmentTypes.DNS || t == AssessmentTypes.HEADERS) null else port, folderId) }
            catch (e: Exception) { errors += "$t: ${e.message}" }
        }
        lastAssessmentIds.value = ids
        message.value = (if (ids.isNotEmpty()) "Completed ${ids.size} assessment(s). " else "") + errors.joinToString("\n")
        busy.value = false
    }

    fun portAudit(asset: AssetEntity, spec: String) = viewModelScope.launch {
        busy.value = true; message.value = null; progress.value = null
        try {
            val ports = ServiceCatalog.parsePorts(spec)
            val id = engine.portAudit(asset, ports) { progress.value = it }
            lastAssessmentIds.value = listOf(id)
            message.value = "Audit complete: ${progress.value?.open?.size ?: 0} open port(s)"
        } catch (e: Exception) { message.value = e.message ?: e.javaClass.simpleName }
        busy.value = false
    }

    fun import(uri: Uri, folderId: Long?) = viewModelScope.launch {
        busy.value = true
        message.value = try {
            val r = engine.importScan(uri, folderId)
            "Imported ${r.findings} finding(s) from ${r.source} across ${r.hosts} host(s); ${r.skipped} duplicate(s) skipped"
        } catch (e: Exception) { "Import failed: ${e.message}" }
        busy.value = false
    }

    fun lookupCve(id: String) = viewModelScope.launch {
        busy.value = true; cve.value = null
        try { cve.value = engine.lookupCve(id) } catch (e: Exception) { message.value = "CVE lookup failed: ${e.message}" }
        busy.value = false
    }

    fun addCveFinding(c: NvdCve, target: String, folderId: Long?) = viewModelScope.launch {
        db.findings().insert(FindingEntity(folderId = folderId, source = "CVE", target = target, title = "${c.id}", severity = c.severity, cvss = c.cvss,
            cve = c.id, description = c.description.take(2000), recommendation = "Apply the vendor patch or mitigation. References: " + c.references.take(3).joinToString(" ")))
        message.value = "${c.id} added to findings"
    }

    fun setStatus(f: FindingEntity, status: String, note: String) = viewModelScope.launch { engine.setStatus(f, status, note) }
    fun deleteFinding(f: FindingEntity) = viewModelScope.launch { db.findings().delete(f.id) }
    fun deleteAssessment(a: AssessmentEntity) = viewModelScope.launch { db.assessments().delete(a.id) }

    fun checks(a: AssessmentEntity): List<CheckResult> = try { json.decodeFromString(a.detailJson) } catch (_: Exception) { emptyList() }

    fun counts(list: List<FindingEntity>): Map<String, Int> {
        val open = list.filter { it.status != FindingStatus.RESOLVED && it.status != FindingStatus.ACCEPTED }
        return Severity.ALL.associateWith { s -> open.count { it.severity == s } }
    }
}
