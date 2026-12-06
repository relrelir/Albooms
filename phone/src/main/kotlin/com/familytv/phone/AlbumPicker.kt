package com.familytv.phone

import androidx.compose.foundation.layout.Box
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.familytv.phone.family.Albums

/**
 * A button with the chosen album; it opens the list. [noneLabel] names the choice without an album
 * ("בלי אלבום" when sending, "כל התמונות" for what to show).
 */
@Composable
fun AlbumPicker(
    albums: List<Albums.Info>,
    selectedId: String?,
    noneLabel: String,
    onSelect: (String?) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    var open by remember { mutableStateOf(false) }
    val selectedName = albums.firstOrNull { it.id == selectedId }?.name ?: noneLabel
    Box(modifier) {
        OutlinedButton(onClick = { open = true }, enabled = enabled) { Text("$selectedName ▾") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(text = { Text(noneLabel) }, onClick = {
                open = false
                onSelect(null)
            })
            albums.forEach { album ->
                DropdownMenuItem(text = { Text(album.name) }, onClick = {
                    open = false
                    onSelect(album.id)
                })
            }
        }
    }
}
