package com.sysadminpro.mobile.core.util

import com.sysadminpro.mobile.core.db.ActivityDao
import com.sysadminpro.mobile.core.db.ActivityEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Local activity history. Never pass secrets in [message]. */
class ActivityLogger(private val dao: ActivityDao) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun log(
        type: String, message: String, status: String = "SUCCESS", folderId: Long? = null,
        connectionId: Long? = null, connectionType: String = "", server: String = "",
    ) {
        scope.launch {
            dao.insert(ActivityEntity(type = type, message = message.take(500), status = status, folderId = folderId,
                connectionId = connectionId, connectionType = connectionType, server = server))
        }
    }
}
