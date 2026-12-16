package dev.quest.assistant

/** Fail-closed guards shared by the submission and approval UI. */
internal object SubmissionPolicy {
    fun canSend(policy:String?, accountAuthorized:Boolean, creditsDisabledConfirmed:Boolean, modelAvailable:Boolean,
                busy:Boolean, prompt:String):Boolean =
        policy in listOf("always","optional") && accountAuthorized && creditsDisabledConfirmed &&
            modelAvailable && !busy && prompt.isNotBlank() && prompt.trim().length<=24_000
    fun requiresApproval(policy:String?, forced:Boolean):Boolean = policy!="optional"||forced
    fun requiresNativeApproval(confirmEach:Boolean,forced:Boolean):Boolean = confirmEach||forced
    fun mediaPreauthorized(active:Boolean,native:Boolean,apps:Boolean,confirmEach:Boolean):Boolean =
        active && native && apps && !confirmEach
    fun requiresDeviceApproval(confirmEach:Boolean,forceStop:Boolean,preauthorized:Boolean):Boolean =
        confirmEach||(forceStop&&!preauthorized)
}
