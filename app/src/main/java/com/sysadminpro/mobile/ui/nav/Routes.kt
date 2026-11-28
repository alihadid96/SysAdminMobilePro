package com.sysadminpro.mobile.ui.nav

import android.net.Uri

object Routes {
    fun tool(base: String, target: String = "", folderId: Long? = null, connId: Long? = null) =
        "$base?target=${Uri.encode(target)}&folderId=${folderId ?: 0}&connId=${connId ?: 0}"
    fun misc(kind: String, target: String = "") = "tool/misc/$kind?target=${Uri.encode(target)}"
    fun folder(id: Long) = "folder/$id"
    fun editConnection(folderId: Long, type: String, id: Long = 0) = "conn_edit?folderId=$folderId&type=$type&id=$id"
    fun report(kind: String, folderId: Long? = null, connId: Long? = null, diagId: Long? = null, assessmentId: Long? = null) =
        "reports/new?kind=${Uri.encode(kind)}&folderId=${folderId ?: 0}&connId=${connId ?: 0}&diagId=${diagId ?: 0}&assessmentId=${assessmentId ?: 0}"
    fun runAssessment(connId: Long? = null, target: String = "", folderId: Long? = null) =
        "sec/run?connId=${connId ?: 0}&target=${Uri.encode(target)}&folderId=${folderId ?: 0}"
    fun activity(folderId: Long? = null) = "activity?folderId=${folderId ?: 0}"
    fun backup(folderId: Long? = null) = "backup?folderId=${folderId ?: 0}"
    fun findings(folderId: Long? = null) = "sec/findings?folderId=${folderId ?: 0}"
}
