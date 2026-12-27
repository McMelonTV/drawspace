package space.owork.draw.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import space.owork.draw.R
import space.owork.draw.descriptionFor
import space.owork.draw.engine.AntiAliasingMode
import space.owork.draw.engine.AppSettings
import space.owork.draw.engine.AppTheme
import space.owork.draw.engine.BackgroundPattern
import space.owork.draw.engine.CanvasLockMode
import space.owork.draw.engine.EraserMode
import space.owork.draw.engine.StrokeSmoothingLevel
import space.owork.draw.engine.StylusButtonAction
import space.owork.draw.labelFor
import space.owork.draw.ui.theme.LocalGlass
import space.owork.draw.ui.theme.glassSurface
import kotlin.math.roundToInt

/**
 * tvOS/iPadOS-inspired two-column Settings screen.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    settings: AppSettings,
    onBack: () -> Unit,
    onUpdateSettings: ((AppSettings) -> AppSettings) -> Unit,
) {
    val res = LocalResources.current
    val p = LocalGlass.current

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(p.background)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {},
            )
            .safeDrawingPadding(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 28.dp, vertical = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(32.dp),
        ) {
            // Left hero column with sculpted opaque Drawspace icon (no transparent-shadow bleed)
            Column(
                modifier = Modifier
                    .weight(0.34f)
                    .fillMaxHeight(),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    GlassIconButton(
                        icon = Icons.AutoMirrored.Outlined.ArrowBack,
                        contentDescription = res.getString(R.string.action_back),
                        size = 40.dp,
                        onClick = onBack,
                    )
                    Text(
                        text = res.getString(R.string.settings),
                        color = p.text,
                        fontSize = 28.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = (-0.7).sp,
                    )
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        val iconShape = RoundedCornerShape(30.dp)
                        Box(
                            modifier = Modifier
                                .size(112.dp)
                                .shadow(if (p.isDark) 24.dp else 14.dp, iconShape, clip = false)
                                .clip(iconShape),
                        ) {
                            Image(
                                painter = painterResource(R.drawable.ic_launcher_background),
                                contentDescription = null,
                                modifier = Modifier.fillMaxSize(),
                            )
                            Image(
                                painter = painterResource(R.drawable.ic_launcher_foreground),
                                contentDescription = "Drawspace",
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                        Text(
                            text = "Drawspace",
                            color = p.text,
                            fontSize = 19.sp,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = (-0.3).sp,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }

            // Right settings groups column
            Column(
                modifier = Modifier
                    .weight(0.66f)
                    .fillMaxHeight()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                GlassSettingsCard(title = res.getString(R.string.appearance)) {
                    Text(res.getString(R.string.app_theme), color = p.text, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        AppTheme.entries.forEach { t ->
                            GlassChip(
                                label = if (t == AppTheme.BLACK) res.getString(R.string.black_amoled) else res.labelFor(t),
                                selected = settings.appTheme == t,
                                onClick = { onUpdateSettings { it.copy(appTheme = t) } },
                            )
                        }
                    }

                    GlassDivider(Modifier.padding(vertical = 4.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 16.dp)) {
                            Text(res.getString(R.string.left_handed_layout), color = p.text, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold)
                            Text(
                                res.getString(R.string.left_handed_description),
                                color = p.secondary,
                                fontSize = 12.5.sp,
                            )
                        }
                        GlassToggle(
                            checked = settings.leftHandedUi,
                            onCheckedChange = { enabled -> onUpdateSettings { it.copy(leftHandedUi = enabled) } },
                        )
                    }
                }

                GlassSettingsCard(title = res.getString(R.string.rendering_line_quality)) {
                    Text(res.getString(R.string.line_anti_aliasing), color = p.text, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold)
                    Text(res.descriptionFor(settings.antiAliasing), color = p.secondary, fontSize = 12.5.sp)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        AntiAliasingMode.entries.forEach { mode ->
                            GlassChip(
                                label = res.labelFor(mode),
                                selected = settings.antiAliasing == mode,
                                onClick = { onUpdateSettings { it.copy(antiAliasing = mode) } },
                            )
                        }
                    }

                    GlassDivider(Modifier.padding(vertical = 4.dp))

                    Text(res.getString(R.string.stroke_smoothing), color = p.text, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold)
                    Text(
                        res.getString(R.string.stroke_smoothing_description),
                        color = p.secondary,
                        fontSize = 12.5.sp,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        StrokeSmoothingLevel.entries.forEach { lvl ->
                            GlassChip(
                                label = res.labelFor(lvl),
                                selected = settings.strokeSmoothing == lvl,
                                onClick = { onUpdateSettings { it.copy(strokeSmoothing = lvl) } },
                            )
                        }
                    }

                    GlassDivider(Modifier.padding(vertical = 4.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 16.dp)) {
                            Text(res.getString(R.string.round_turns_line_ends), color = p.text, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold)
                            Text(
                                res.getString(R.string.round_turns_description),
                                color = p.secondary,
                                fontSize = 12.5.sp,
                            )
                        }
                        GlassToggle(
                            checked = settings.roundTurnsAndEnds,
                            onCheckedChange = { enabled -> onUpdateSettings { it.copy(roundTurnsAndEnds = enabled) } },
                        )
                    }
                }

                GlassSettingsCard(title = res.getString(R.string.stylus_navigation)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 16.dp)) {
                            Text(res.getString(R.string.stylus_only_mode_by_default), color = p.text, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold)
                            Text(
                                res.getString(R.string.stylus_only_description),
                                color = p.secondary,
                                fontSize = 12.5.sp,
                            )
                        }
                        GlassToggle(
                            checked = settings.stylusOnlyDefault,
                            onCheckedChange = { enabled -> onUpdateSettings { it.copy(stylusOnlyDefault = enabled) } },
                        )
                    }

                    GlassDivider(Modifier.padding(vertical = 4.dp))

                    Text(res.getString(R.string.eraser_mode), color = p.text, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold)
                    Text(res.descriptionFor(settings.eraserMode), color = p.secondary, fontSize = 12.5.sp)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        EraserMode.entries.forEach { mode ->
                            GlassChip(
                                label = res.labelFor(mode),
                                selected = settings.eraserMode == mode,
                                onClick = { onUpdateSettings { it.copy(eraserMode = mode) } },
                            )
                        }
                    }

                    GlassDivider(Modifier.padding(vertical = 4.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 16.dp)) {
                            Text(res.getString(R.string.pressure_eraser), color = p.text, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold)
                            Text(
                                res.getString(R.string.pressure_eraser_description),
                                color = p.secondary,
                                fontSize = 12.5.sp,
                            )
                        }
                        GlassToggle(
                            checked = settings.pressureEraser,
                            onCheckedChange = { enabled -> onUpdateSettings { it.copy(pressureEraser = enabled) } },
                        )
                    }

                    if (settings.pressureEraser) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(res.getString(R.string.press_threshold), color = p.secondary, fontSize = 12.5.sp)
                            GlassSlider(
                                value = settings.pressureEraserThreshold,
                                onValueChange = { v -> onUpdateSettings { it.copy(pressureEraserThreshold = v) } },
                                valueRange = 0f..1f,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                "${(settings.pressureEraserThreshold * 100).roundToInt()}%",
                                color = p.secondary,
                                fontSize = 12.5.sp,
                                modifier = Modifier.width(38.dp),
                            )
                        }
                    }

                    GlassDivider(Modifier.padding(vertical = 4.dp))

                    Text(res.getString(R.string.stylus_side_button), color = p.text, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold)
                    Text(res.descriptionFor(settings.stylusButtonAction), color = p.secondary, fontSize = 12.5.sp)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        StylusButtonAction.entries.forEach { action ->
                            GlassChip(
                                label = res.labelFor(action),
                                selected = settings.stylusButtonAction == action,
                                onClick = { onUpdateSettings { it.copy(stylusButtonAction = action) } },
                            )
                        }
                    }

                    GlassDivider(Modifier.padding(vertical = 4.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 16.dp)) {
                            Text(res.getString(R.string.multi_finger_tap_gestures), color = p.text, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold)
                            Text(
                                res.getString(R.string.multi_finger_gestures_description),
                                color = p.secondary,
                                fontSize = 12.5.sp,
                            )
                        }
                        GlassToggle(
                            checked = settings.multiFingerTapGestures,
                            onCheckedChange = { enabled -> onUpdateSettings { it.copy(multiFingerTapGestures = enabled) } },
                        )
                    }

                    GlassDivider(Modifier.padding(vertical = 4.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 16.dp)) {
                            Text(res.getString(R.string.long_press_eyedropper), color = p.text, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold)
                            Text(
                                res.getString(R.string.eyedropper_description),
                                color = p.secondary,
                                fontSize = 12.5.sp,
                            )
                        }
                        GlassToggle(
                            checked = settings.longPressEyedropper,
                            onCheckedChange = { enabled -> onUpdateSettings { it.copy(longPressEyedropper = enabled) } },
                        )
                    }

                    GlassDivider(Modifier.padding(vertical = 4.dp))

                    Text(res.getString(R.string.default_canvas_lock_mode), color = p.text, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        CanvasLockMode.entries.forEach { mode ->
                            GlassChip(
                                label = res.labelFor(mode),
                                selected = settings.defaultLockMode == mode,
                                onClick = { onUpdateSettings { it.copy(defaultLockMode = mode) } },
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 16.dp)) {
                            Text(res.getString(R.string.lock_panning), color = p.text, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold)
                            Text(
                                res.getString(R.string.lock_panning_description),
                                color = p.secondary,
                                fontSize = 12.5.sp,
                            )
                        }
                        GlassToggle(
                            checked = settings.lockPan,
                            onCheckedChange = { locked -> onUpdateSettings { it.copy(lockPan = locked) } },
                        )
                    }
                }

                GlassSettingsCard(title = res.getString(R.string.new_canvas_defaults)) {
                    Text(res.getString(R.string.default_background_pattern), color = p.text, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        BackgroundPattern.entries.forEach { pat ->
                            GlassChip(
                                label = res.labelFor(pat),
                                selected = settings.defaultPattern == pat,
                                onClick = { onUpdateSettings { it.copy(defaultPattern = pat) } },
                            )
                        }
                    }

                    if (settings.defaultPattern != BackgroundPattern.BLANK) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                res.getString(R.string.default_spacing, settings.defaultPatternSpacingPx.roundToInt()),
                                color = p.secondary,
                                fontSize = 12.sp,
                            )
                            GlassSlider(
                                value = settings.defaultPatternSpacingPx,
                                onValueChange = { v -> onUpdateSettings { it.copy(defaultPatternSpacingPx = v) } },
                                valueRange = 20f..160f,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }

                Spacer(Modifier.height(20.dp))
            }
        }
    }
}

@Composable
private fun GlassSettingsCard(
    title: String,
    content: @Composable () -> Unit,
) {
    val p = LocalGlass.current
    val shape = RoundedCornerShape(20.dp)
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        GlassSectionLabel(
            text = title,
            modifier = Modifier.padding(start = 8.dp),
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .glassSurface(shape, p, fill = p.elevated, bordered = true)
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            content()
        }
    }
}
