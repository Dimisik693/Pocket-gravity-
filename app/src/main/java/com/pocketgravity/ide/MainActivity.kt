package com.pocketgravity.ide

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.viewmodel.compose.viewModel
import com.pocketgravity.ide.ui.MainScreen
import com.pocketgravity.ide.ui.MainViewModel
import com.pocketgravity.ide.ui.PocketGravityTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            PocketGravityTheme {
                val vm: MainViewModel = viewModel()
                val folderPicker = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.OpenDocumentTree()
                ) { uri ->
                    if (uri != null) {
                        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or
                            Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                        runCatching { contentResolver.takePersistableUriPermission(uri, flags) }
                        vm.onFolderSelected(uri)
                    }
                }

                MainScreen(
                    viewModel = vm,
                    onPickFolder = { folderPicker.launch(null) }
                )
            }
        }
    }
}
