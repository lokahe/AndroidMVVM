package com.lokahe.backend.rovortex.model

/** GET /api/config 响应：revision 单调递增，values 是当前平台可见的全部参数。 */
data class RemoteConfigResponse(
    val revision: Long,
    val values: Map<String, String> = emptyMap(),
)
