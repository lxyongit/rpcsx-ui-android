package net.rpcsx.dialogs

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.platform.ComposeView
import androidx.fragment.app.DialogFragment
import net.rpcsx.RPCSXTheme

class GameMenuDialogFragment(
    private val onLayoutClicked: () -> Unit,
    private val onRefreshLayoutClicked: () -> Unit,
    private val onSettingsClicked: () -> Unit,
    private val onExitClicked: () -> Unit,
) : DialogFragment() {

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        return ComposeView(requireContext()).apply {
            setBackgroundColor(android.graphics.Color.TRANSPARENT)
            setContent {
                RPCSXTheme {
                    GameMenuDialog(
                        isVisible = true,
                        onDismiss = { dismiss() },
                        onLayoutClicked = {
                            onLayoutClicked()
                            dismiss()
                        },
                        onRefreshLayoutClicked = {
                            onRefreshLayoutClicked()
                            dismiss()
                        },
                        onSettingsClicked = {
                            onSettingsClicked()
                            dismiss()
                        },
                        onExitClicked = {
                            onExitClicked()
                            dismiss()
                        }
                    )
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        dialog?.window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent)
            setLayout(
                (resources.displayMetrics.widthPixels * 0.9).toInt(),
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
    }
}
