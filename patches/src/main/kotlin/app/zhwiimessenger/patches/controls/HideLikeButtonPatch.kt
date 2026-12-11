package app.zhwiimessenger.patches.controls

import app.morphe.patcher.extensions.InstructionExtensions.addInstructionsWithLabels
import app.morphe.patcher.extensions.InstructionExtensions.getInstruction
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.patch.classDefForEach
import app.morphe.patcher.patch.mutableClassDefBy
import app.morphe.patcher.util.smali.ExternalLabel
import app.zhwiimessenger.patches.MessengerTarget
import com.android.tools.smali.dexlib2.iface.ClassDef
import com.android.tools.smali.dexlib2.iface.Method
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.StringReference

/*
 * Messenger 588 draws the like button from a chat bar plugin (LX/5sU; in build 347617497). The bar asks each
 * plugin whether it's visible before drawing it; answering no for this one keeps the thumbs up off the bar.
 * It is part of the Telegram-style look: with that switch on (Translucent chat bars > Telegram-style look) the answer is no,
 * and with it off Messenger's own answer stands. The extension is asked first, each time the bar draws.
 * Found by shape, not by its obfuscated name: its five-argument builder loads "xapp_composer" and it has one
 * yes-or-no method taking one object.
 */

private const val HIDE_LIKE_BUTTON_CALL = "Lapp/zhwiimessenger/extension/IosBars;->hideLikeButton()Z"

private fun Method.isVisibilityCheck() =
    returnType == "Z" && parameterTypes.size == 1 && parameterTypes[0].startsWith("L")

private fun Method.buildsLikeButton() =
    parameterTypes.size == 5 && returnType.startsWith("L") &&
        implementation?.instructions?.any {
            ((it as? ReferenceInstruction)?.reference as? StringReference)?.string == "xapp_composer"
        } == true

private fun ClassDef.isLikeButton() =
    methods.any { it.buildsLikeButton() } && methods.count { it.isVisibilityCheck() } == 1

@Suppress("unused")
val hideLikeButtonPatch = bytecodePatch(
    name = "Hide the like button",
    description = "Takes the thumbs up button off the chat's message box while the Telegram-style look switch is on.",
    default = true,
) {
    compatibleWith(MessengerTarget.COMPATIBILITY)
    dependsOn(settingsExtension)

    execute {
        val found = mutableListOf<String>()
        classDefForEach { if (it.isLikeButton()) found.add(it.type) }
        val type = found.singleOrNull()
            ?: throw PatchException("Hide the like button: expected one like button, found ${found.size}")
        mutableClassDefBy(type).methods.single { it.isVisibilityCheck() }.apply {
            addInstructionsWithLabels(
                0,
                """
                    invoke-static {}, $HIDE_LIKE_BUTTON_CALL
                    move-result v0
                    if-eqz v0, :keep
                    const/4 v0, 0x0
                    return v0
                """,
                ExternalLabel("keep", getInstruction(0)),
            )
        }
    }
}
