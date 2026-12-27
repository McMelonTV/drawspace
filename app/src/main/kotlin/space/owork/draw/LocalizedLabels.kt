package space.owork.draw

import android.content.res.Resources
import space.owork.draw.engine.AntiAliasingMode
import space.owork.draw.engine.AppTheme
import space.owork.draw.engine.BackgroundPattern
import space.owork.draw.engine.CanvasLockMode
import space.owork.draw.engine.CanvasPreset
import space.owork.draw.engine.EraserMode
import space.owork.draw.engine.StrokeSmoothingLevel
import space.owork.draw.engine.StylusButtonAction

internal fun Resources.labelFor(value: AppTheme): String = when (value) {
    AppTheme.LIGHT -> getString(R.string.light)
    AppTheme.DARK -> getString(R.string.dark)
    AppTheme.BLACK -> getString(R.string.black)
}

internal fun Resources.labelFor(value: BackgroundPattern): String = when (value) {
    BackgroundPattern.BLANK -> getString(R.string.blank)
    BackgroundPattern.DOT_GRID -> getString(R.string.dot_grid)
    BackgroundPattern.SQUARE_GRID -> getString(R.string.grid)
    BackgroundPattern.LINED -> getString(R.string.lined)
    BackgroundPattern.ISOMETRIC -> getString(R.string.isometric)
    BackgroundPattern.CROSS_GRID -> getString(R.string.crosses)
}

internal fun Resources.labelFor(value: AntiAliasingMode): String = when (value) {
    AntiAliasingMode.OFF -> getString(R.string.action_off)
    AntiAliasingMode.STANDARD -> getString(R.string.standard)
    AntiAliasingMode.HIGH -> getString(R.string.action_high)
    AntiAliasingMode.ULTRA -> getString(R.string.ultra_ssaa)
}

internal fun Resources.descriptionFor(value: AntiAliasingMode): String = when (value) {
    AntiAliasingMode.OFF -> getString(R.string.aa_off_description)
    AntiAliasingMode.STANDARD -> getString(R.string.aa_standard_description)
    AntiAliasingMode.HIGH -> getString(R.string.aa_high_description)
    AntiAliasingMode.ULTRA -> getString(R.string.aa_ultra_description)
}

internal fun Resources.labelFor(value: StrokeSmoothingLevel): String = when (value) {
    StrokeSmoothingLevel.OFF -> getString(R.string.action_off)
    StrokeSmoothingLevel.LOW -> getString(R.string.action_low)
    StrokeSmoothingLevel.MEDIUM -> getString(R.string.medium)
    StrokeSmoothingLevel.HIGH -> getString(R.string.action_high)
}

internal fun Resources.labelFor(value: StylusButtonAction): String = when (value) {
    StylusButtonAction.ERASER -> getString(R.string.hold_to_erase)
    StylusButtonAction.EYEDROPPER -> getString(R.string.hold_for_eyedropper)
    StylusButtonAction.UNDO -> getString(R.string.press_to_undo)
    StylusButtonAction.NONE -> getString(R.string.action_off)
}

internal fun Resources.descriptionFor(value: StylusButtonAction): String = when (value) {
    StylusButtonAction.ERASER -> getString(R.string.stylus_eraser_description)
    StylusButtonAction.EYEDROPPER -> getString(R.string.stylus_eyedropper_description)
    StylusButtonAction.UNDO -> getString(R.string.stylus_undo_description)
    StylusButtonAction.NONE -> getString(R.string.stylus_disabled_description)
}

internal fun Resources.labelFor(value: EraserMode): String = when (value) {
    EraserMode.STROKE -> getString(R.string.stroke)
    EraserMode.PARTIAL -> getString(R.string.partial)
}

internal fun Resources.descriptionFor(value: EraserMode): String = when (value) {
    EraserMode.STROKE -> getString(R.string.stroke_eraser_description)
    EraserMode.PARTIAL -> getString(R.string.partial_eraser_description)
}

internal fun Resources.labelFor(value: CanvasLockMode): String = when (value) {
    CanvasLockMode.UNLOCKED -> getString(R.string.unlocked)
    CanvasLockMode.LOCK_ROTATION -> getString(R.string.lock_rotation)
    CanvasLockMode.LOCK_ZOOM -> getString(R.string.lock_zoom)
    CanvasLockMode.LOCK_ZOOM_AND_ROTATION -> getString(R.string.lock_zoom_rotation)
}

internal fun Resources.labelFor(preset: CanvasPreset): String = when (preset.id) {
    "tablet_11_2k5" -> getString(R.string.tablet_screen)
    "full_hd" -> getString(R.string.full_hd_16_9)
    "uhd_4k" -> getString(R.string.canvas_4k)
    "square_2k" -> getString(R.string.square_2k)
    "a4_300" -> getString(R.string.a4_print)
    "letter_300" -> getString(R.string.us_letter)
    "sketchbook_portrait" -> getString(R.string.portrait_sketch)
    else -> preset.label
}
