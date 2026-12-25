package ru.e1173.nookast.designsystem.connection

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import ru.e1173.nookast.R
import ru.e1173.nookast.designsystem.LocalNookastColors
import ru.e1173.nookast.designsystem.NookShapes
import ru.e1173.nookast.designsystem.NookSpacing
import ru.e1173.nookast.designsystem.NookType

/** A calm moment for a story's miniature: sound runs directly, the buffer is full. */
private val SampleScene = SceneModel(
    net = LinkState.OK,
    netMs = 41,
    server = LinkState.OK,
    serverMs = 63,
    host = LinkState.OK,
    hostMs = 118,
    local = false,
    fromServer = false,
    runwaySeconds = 120f,
    filling = false,
    level = RunwayLevel.NORMAL,
    bandwidthMbps = 1.8f,
    flow = .4f,
    fetchPercent = null,
    offer = false,
    shareLeft = .65f,
    running = false,
    focus = null,
)

/**
 * One story in Settings → Appearance → «Delivery picture» (DEC-069, DEC-105): a still miniature of its scene and
 * the name. The chosen one is tinted and opens: the scene in full width with its [labels], alive, the whole story
 * and who it suits.
 */
@Composable
fun NookStoryRow(story: ConnectionStory, selected: Boolean, labels: SceneLabels, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val colors = LocalNookastColors.current
    Column(
        modifier
            .fillMaxWidth()
            .padding(4.dp)
            .clip(NookShapes.m)
            .background(if (selected) colors.tintContainer else Color.Transparent)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = NookSpacing.s, vertical = if (selected) NookSpacing.s else 4.dp),
    ) {
        if (selected) {
            NookStoryScene(story, Modifier.fillMaxWidth(), labels, live = true)
            Column(Modifier.padding(horizontal = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(story.strings.name), Modifier.padding(top = NookSpacing.s), style = NookType.rowTitle, color = colors.textPrimary)
                Text(stringResource(story.strings.text), style = NookType.bodySmall, color = colors.textPrimary)
                Text(stringResource(story.strings.suits), Modifier.padding(bottom = 4.dp), style = NookType.bodySmall, color = colors.textSecondary)
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(NookSpacing.m)) {
                NookStoryScene(story, Modifier.width(MINI_W))
                Text(stringResource(story.strings.name), style = NookType.rowTitle, color = colors.textPrimary, modifier = Modifier.weight(1f))
            }
        }
    }
}

/** The scene of [story] at a calm moment, in the width [modifier] gives it; without [labels] it has no words. */
@Composable
fun NookStoryScene(story: ConnectionStory, modifier: Modifier = Modifier, labels: SceneLabels = NoLabels, live: Boolean = false) {
    NookConnectionScene(
        model = SampleScene,
        labels = labels,
        story = story,
        colors = connectionPalette(LocalNookastColors.current, null).scene,
        contentDescription = "",
        modifier = modifier.aspectRatio(SCENE_W / SCENE_H).clip(RoundedCornerShape(12.dp)).clearAndSetSemantics {},
        live = live,
    )
}

private val NoLabels = SceneLabels("", false, false, null, emptyList(), false, "", "")
private val MINI_W = 96.dp
