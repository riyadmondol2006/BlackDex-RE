package top.niunaijun.blackdex.view.dumps

import android.app.Dialog
import android.os.Bundle
import androidx.core.os.bundleOf
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import top.niunaijun.blackdex.R

/**
 * Restorable yes/no confirmation. The positive button delivers a fragment result under
 * [ARG_REQUEST_KEY] carrying [RESULT_PAYLOAD], so it keeps working after rotation.
 */
class ConfirmActionDialog : DialogFragment() {

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val args = requireArguments()
        return MaterialAlertDialogBuilder(requireContext())
            .setTitle(args.getString(ARG_TITLE))
            .setMessage(args.getString(ARG_MESSAGE))
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(args.getString(ARG_POSITIVE)) { _, _ ->
                parentFragmentManager.setFragmentResult(
                    args.getString(ARG_REQUEST_KEY).orEmpty(),
                    bundleOf(RESULT_PAYLOAD to args.getString(ARG_PAYLOAD))
                )
            }
            .create()
    }

    companion object {
        private const val ARG_REQUEST_KEY = "request_key"
        private const val ARG_TITLE = "title"
        private const val ARG_MESSAGE = "message"
        private const val ARG_POSITIVE = "positive"
        private const val ARG_PAYLOAD = "payload"
        const val RESULT_PAYLOAD = "payload"

        fun show(
            fm: FragmentManager,
            requestKey: String,
            title: String,
            message: String,
            positive: String,
            payload: String? = null,
        ) {
            if (fm.isStateSaved || fm.findFragmentByTag(requestKey) != null) return
            ConfirmActionDialog().apply {
                arguments = bundleOf(
                    ARG_REQUEST_KEY to requestKey,
                    ARG_TITLE to title,
                    ARG_MESSAGE to message,
                    ARG_POSITIVE to positive,
                    ARG_PAYLOAD to payload,
                )
            }.show(fm, requestKey)
        }
    }
}
