package com.enve.app.playback.upnp

internal data class ZoneMember(val uuid: String, val name: String)

internal data class ZoneGroup(val coordinator: String, val members: List<ZoneMember>)

internal object ZoneGroupTopology {
    const val SERVICE_ACTION = "GetZoneGroupState"
    private const val MAX_GROUPS = 64

    fun parse(xml: String): List<ZoneGroup> =
        UpnpXml.parse(xml).descendants("ZoneGroup").take(MAX_GROUPS).mapNotNull { group ->
            val coordinator = group.getAttribute("Coordinator").trim()
            val members = group.children("ZoneGroupMember")
            if (coordinator.isEmpty() || members.none { it.getAttribute("UUID") == coordinator }) {
                return@mapNotNull null
            }
            val visible = members
                .filter { it.getAttribute("Invisible") != "1" && it.getAttribute("IsZoneBridge") != "1" }
                .mapNotNull { member ->
                    val uuid = member.getAttribute("UUID").trim().ifEmpty { return@mapNotNull null }
                    ZoneMember(uuid, member.getAttribute("ZoneName").trim())
                }
                .sortedByDescending { it.uuid == coordinator }
            ZoneGroup(coordinator, visible).takeIf { visible.isNotEmpty() }
        }

    fun speakers(groups: List<ZoneGroup>, devices: Map<String, DeviceDescription>): List<Speaker> =
        groups.mapNotNull { group ->
            val device = devices[group.coordinator] ?: return@mapNotNull null
            val name = group.members.map { it.name }.filter { it.isNotEmpty() }.distinct().joinToString(" + ")
            device.speaker(id = group.coordinator, name = name.ifEmpty { device.name })
        }.distinctBy { it.id }
}
