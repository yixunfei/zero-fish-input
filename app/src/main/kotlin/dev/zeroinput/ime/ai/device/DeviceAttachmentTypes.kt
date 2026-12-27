package dev.zeroinput.ime.ai.device

import dev.zeroinput.ai.api.DeviceAgentPolicy
import dev.zeroinput.ai.api.DeviceStage6Capability
import dev.zeroinput.ai.api.DeviceStage6Target
import dev.zeroinput.userdata.AiProviderProfile

/** No model credentials or task content are retained by the capability snapshot. */
internal data class DeviceModelMedia(val images: Boolean = false, val audio: Boolean = false) {
    fun supports(mime: String): Boolean = when {
        mime == "text/plain" -> true
        mime.startsWith("image/") -> images
        mime.startsWith("audio/") -> audio
        else -> false
    }

    fun supports(capability: DeviceStage6Capability): Boolean = when (capability) {
        DeviceStage6Capability.CAMERA -> images
        DeviceStage6Capability.MICROPHONE -> audio
        DeviceStage6Capability.MEDIA -> images || audio
        else -> true
    }

    companion object {
        fun from(profile: AiProviderProfile?) = DeviceModelMedia(
            profile?.supportsImages == true, profile?.supportsAudio == true && profile.protocol.supportsAudio)
    }
}

internal object DeviceAttachmentTypes {
    private val types = mapOf(
        "text/plain" to DeviceStage6Capability.FILES,
        "image/jpeg" to DeviceStage6Capability.MEDIA,
        "image/png" to DeviceStage6Capability.MEDIA,
        "image/webp" to DeviceStage6Capability.MEDIA,
        "audio/wav" to DeviceStage6Capability.MEDIA,
        "audio/x-wav" to DeviceStage6Capability.MEDIA,
        "audio/mpeg" to DeviceStage6Capability.MEDIA,
    )

    fun allowed(policy: DeviceAgentPolicy, media: DeviceModelMedia) =
        types.keys.filter { permitted(policy, it, media) != null }.toTypedArray()

    fun category(mime: String?) = types[mime]

    fun permitted(policy: DeviceAgentPolicy, mime: String, media: DeviceModelMedia) =
        category(mime)?.takeIf { policy.permitsStage6(it) && media.supports(mime) }

    /** The complete encoded address is also the approval target. Never shorten it. */
    fun validTarget(address: String) = DeviceStage6Target.validId(address) && address.startsWith("content://")
}
