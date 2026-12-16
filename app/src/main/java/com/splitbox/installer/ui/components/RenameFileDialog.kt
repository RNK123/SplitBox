package com.splitbox.installer.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.splitbox.installer.R
import com.splitbox.installer.core.StorageScanner
import com.splitbox.installer.model.DiscoveredFile

@Composable
fun RenameFileDialog(
    file: DiscoveredFile,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val (initialBase, extension) = remember(file.name) {
        StorageScanner.splitFileName(file.name)
    }
    var nameField by remember(file.path) {
        mutableStateOf(
            TextFieldValue(
                text = initialBase,
                selection = TextRange(initialBase.length)
            )
        )
    }

    val targetName = remember(file.name, nameField.text) {
        StorageScanner.buildTargetFileName(file.name, nameField.text)
    }
    val isUnchanged = targetName == file.name
    val validationError = remember(targetName, file.name) {
        StorageScanner.validateFileName(targetName, currentName = file.name)
    }
    val showError = !isUnchanged && validationError != null
    val canConfirm = !isUnchanged && validationError == null

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(
                painter = painterResource(R.drawable.ic_edit),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary
            )
        },
        title = {
            Text(
                text = "Renommer le fichier",
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = nameField,
                    onValueChange = { nameField = it },
                    label = { Text("Nouveau nom") },
                    suffix = if (extension.isNotEmpty()) {
                        {
                            Text(
                                text = extension,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    } else {
                        null
                    },
                    trailingIcon = {
                        if (nameField.text.isNotEmpty()) {
                            IconButton(
                                onClick = { nameField = TextFieldValue("") }
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_close),
                                    contentDescription = "Effacer",
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    },
                    isError = showError,
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(
                        onDone = {
                            if (canConfirm) {
                                onConfirm(nameField.text)
                            }
                        }
                    ),
                    supportingText = {
                        if (showError) {
                            Text(
                                text = validationError.orEmpty(),
                                color = MaterialTheme.colorScheme.error
                            )
                        } else {
                            Text(
                                text = "Dossier : ${file.parentFolder}",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(nameField.text) },
                enabled = canConfirm
            ) {
                Text("Renommer", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Annuler")
            }
        }
    )
}
