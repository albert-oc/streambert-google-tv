package com.albertoc.streamberttv.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import com.albertoc.streamberttv.ui.theme.Accent
import com.albertoc.streamberttv.ui.theme.Muted
import com.albertoc.streamberttv.ui.theme.OnBg
import com.albertoc.streamberttv.ui.theme.Surface as AppSurface

data class DropdownOption(
    val value: String,
    val label: String,
)

/**
 * Compact TV dropdown: one focused field; OK opens a scrollable option list.
 */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun TvDropdown(
    label: String,
    value: String,
    options: List<DropdownOption>,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(false) }
    val selectedLabel = options.firstOrNull { it.value == value }?.label ?: value
    val shape = RoundedCornerShape(10.dp)

    Column(
        modifier = modifier.widthIn(min = 220.dp, max = 420.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(label, color = Muted)

        Box(modifier = Modifier.fillMaxWidth()) {
            Surface(
                onClick = { expanded = !expanded },
                modifier = Modifier.fillMaxWidth(),
                scale = ClickableSurfaceDefaults.scale(focusedScale = 1.03f),
                shape = ClickableSurfaceDefaults.shape(shape = shape),
                colors = ClickableSurfaceDefaults.colors(
                    containerColor = AppSurface,
                    contentColor = OnBg,
                    focusedContainerColor = AppSurface,
                    focusedContentColor = OnBg,
                ),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(selectedLabel)
                    Text(if (expanded) "▴" else "▾", color = Muted)
                }
            }

            if (expanded) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 56.dp)
                        .heightIn(max = 280.dp)
                        .clip(shape)
                        .background(AppSurface)
                        .verticalScroll(rememberScrollState()),
                ) {
                    options.forEach { option ->
                        val selected = option.value == value
                        Surface(
                            onClick = {
                                onSelect(option.value)
                                expanded = false
                            },
                            modifier = Modifier.fillMaxWidth(),
                            scale = ClickableSurfaceDefaults.scale(focusedScale = 1.02f),
                            colors = ClickableSurfaceDefaults.colors(
                                containerColor = if (selected) Accent.copy(alpha = 0.22f) else AppSurface,
                                contentColor = OnBg,
                                focusedContainerColor = Accent.copy(alpha = 0.4f),
                                focusedContentColor = OnBg,
                            ),
                        ) {
                            Text(
                                text = if (selected) "✓  ${option.label}" else option.label,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}
