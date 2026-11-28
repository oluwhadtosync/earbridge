package com.tosin.earbridge.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.tosin.earbridge.data.model.LanguageCatalog
import com.tosin.earbridge.data.model.SupportedLanguage

@Composable
fun LanguagePairSelector(
    srcLanguage: SupportedLanguage,
    tgtLanguage: SupportedLanguage,
    onSrcLanguageChanged: (SupportedLanguage) -> Unit,
    onTgtLanguageChanged: (SupportedLanguage) -> Unit,
    onSwapLanguages: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        // They Speak Dropdown
        LanguageDropdownButton(
            title = "They speak",
            selected = srcLanguage,
            onSelect = onSrcLanguageChanged,
            filterSourceOnly = true,
            modifier = Modifier.weight(1f)
        )

        // Swap Button
        FilledIconButton(
            onClick = onSwapLanguages,
            colors = IconButtonDefaults.filledIconButtonColors(
                containerColor = MaterialTheme.colorScheme.primaryContainer
            ),
            modifier = Modifier.padding(horizontal = 8.dp)
        ) {
            Icon(
                imageVector = Icons.Default.SwapHoriz,
                contentDescription = "Swap Languages",
                tint = MaterialTheme.colorScheme.onPrimaryContainer
            )
        }

        // I Hear Dropdown
        LanguageDropdownButton(
            title = "You hear",
            selected = tgtLanguage,
            onSelect = onTgtLanguageChanged,
            filterSourceOnly = false,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun LanguageDropdownButton(
    title: String,
    selected: SupportedLanguage,
    onSelect: (SupportedLanguage) -> Unit,
    filterSourceOnly: Boolean,
    modifier: Modifier = Modifier
) {
    var expanded by remember { mutableStateOf(false) }
    val availableLanguages = remember(filterSourceOnly) {
        if (filterSourceOnly) {
            LanguageCatalog.languages.filter { it.supportsAsSource }
        } else {
            LanguageCatalog.languages
        }
    }

    Box(modifier = modifier) {
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = true }
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                androidx.compose.foundation.layout.Column {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "${selected.flag} ${selected.name}",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                Icon(
                    imageVector = Icons.Default.ArrowDropDown,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false }
        ) {
            availableLanguages.forEach { lang ->
                DropdownMenuItem(
                    text = {
                        Text(text = "${lang.flag} ${lang.name} (${lang.nativeName})")
                    },
                    onClick = {
                        onSelect(lang)
                        expanded = false
                    }
                )
            }
        }
    }
}
