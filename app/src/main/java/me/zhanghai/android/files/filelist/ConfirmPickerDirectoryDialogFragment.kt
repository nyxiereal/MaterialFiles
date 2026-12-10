package me.zhanghai.android.files.filelist

import android.app.Dialog
import android.os.Bundle
import androidx.appcompat.app.AppCompatDialogFragment
import androidx.fragment.app.Fragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java8.nio.file.Path
import kotlinx.parcelize.Parcelize
import kotlinx.parcelize.WriteWith
import me.zhanghai.android.files.R
import me.zhanghai.android.files.navigation.NavigationRootMapLiveData
import me.zhanghai.android.files.util.ParcelableArgs
import me.zhanghai.android.files.util.ParcelableParceler
import me.zhanghai.android.files.util.args
import me.zhanghai.android.files.util.putArgs
import me.zhanghai.android.files.util.valueCompat

class ConfirmPickerDirectoryDialogFragment : AppCompatDialogFragment() {
    private val args by args<Args>()

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val caller = requireActivity().callingPackage
        val packageManager = requireContext().packageManager
        val label = caller?.let {
            runCatching { packageManager.getApplicationInfo(it, 0).loadLabel(packageManager) }
                .getOrNull()
        } ?: getString(R.string.picker_requesting_app)
        val folderName = NavigationRootMapLiveData.valueCompat[args.path]?.getName(requireContext())
            ?: args.folderName
        return MaterialAlertDialogBuilder(requireContext(), theme)
            .setTitle(R.string.picker_use_folder)
            .setMessage(getString(
                if (args.writable) R.string.picker_tree_consent_write
                else R.string.picker_tree_consent_read,
                label, folderName
            ))
            .setPositiveButton(R.string.picker_use_folder) { _, _ ->
                (requireParentFragment() as Listener).confirmPickerDirectory(args.path, args.writable)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .create()
    }

    companion object {
        fun show(path: Path, folderName: String, writable: Boolean, fragment: Fragment) {
            val manager = fragment.childFragmentManager
            val tag = ConfirmPickerDirectoryDialogFragment::class.java.name
            if (manager.findFragmentByTag(tag) != null || manager.isStateSaved) return
            ConfirmPickerDirectoryDialogFragment().putArgs(Args(path, folderName, writable))
                .show(manager, tag)
        }
    }

    @Parcelize
    class Args(
        val path: @WriteWith<ParcelableParceler> Path,
        val folderName: String,
        val writable: Boolean
    ) : ParcelableArgs

    interface Listener {
        fun confirmPickerDirectory(path: Path, writable: Boolean)
    }
}
