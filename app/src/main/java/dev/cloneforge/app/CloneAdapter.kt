package dev.cloneforge.app

import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.util.LruCache
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.color.MaterialColors

data class CloneItem(
    val entry: CloneHistoryStore.CloneEntry,
    val isInstalled: Boolean,
    val hasApk: Boolean = false
)

class CloneAdapter(
    private val onOpenClick: (CloneHistoryStore.CloneEntry) -> Unit,
    private val onInstallClick: (CloneHistoryStore.CloneEntry) -> Unit,
    private val onUninstallClick: (CloneHistoryStore.CloneEntry) -> Unit,
    private val onRemoveClick: (CloneHistoryStore.CloneEntry) -> Unit,
    private val onSelectionChanged: (selectedCount: Int) -> Unit,
    private val onCardClick: ((CloneHistoryStore.CloneEntry) -> Unit)? = null,
    private val onBindAccountClick: ((CloneHistoryStore.CloneEntry) -> Unit)? = null
) : ListAdapter<CloneItem, CloneAdapter.CloneViewHolder>(Diff) {

    val selectedClonePackages = LinkedHashSet<String>()
    var isSelectionMode: Boolean = false
        private set

    private val iconCache = LruCache<String, Drawable>(64)

    fun clearIconCache() {
        iconCache.evictAll()
    }

    fun setSelectionMode(enabled: Boolean) {
        if (isSelectionMode != enabled) {
            isSelectionMode = enabled
            if (!enabled) {
                selectedClonePackages.clear()
            }
            notifyDataSetChanged()
            onSelectionChanged(selectedClonePackages.size)
        }
    }

    fun selectAll() {
        if (!isSelectionMode) isSelectionMode = true
        selectedClonePackages.clear()
        for (i in 0 until itemCount) {
            selectedClonePackages.add(getItem(i).entry.clonePackage)
        }
        notifyDataSetChanged()
        onSelectionChanged(selectedClonePackages.size)
    }

    fun deselectAll() {
        selectedClonePackages.clear()
        notifyDataSetChanged()
        onSelectionChanged(0)
    }

    fun toggleSelection(clonePackage: String) {
        if (!isSelectionMode) isSelectionMode = true
        if (selectedClonePackages.contains(clonePackage)) {
            selectedClonePackages.remove(clonePackage)
        } else {
            selectedClonePackages.add(clonePackage)
        }
        notifyDataSetChanged()
        onSelectionChanged(selectedClonePackages.size)
    }

    fun getSelectedItems(): List<CloneItem> {
        val list = ArrayList<CloneItem>()
        for (i in 0 until itemCount) {
            val item = getItem(i)
            if (selectedClonePackages.contains(item.entry.clonePackage)) {
                list.add(item)
            }
        }
        return list
    }

    override fun submitList(list: List<CloneItem>?) {
        if (selectedClonePackages.isNotEmpty() && list != null) {
            val valid = list.map { it.entry.clonePackage }.toSet()
            selectedClonePackages.retainAll(valid)
        }
        super.submitList(list)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): CloneViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_clone, parent, false)
        return CloneViewHolder(
            view,
            iconCache,
            onOpenClick,
            onInstallClick,
            onUninstallClick,
            onRemoveClick,
            onCardClick,
            onBindAccountClick
        )
    }

    override fun onBindViewHolder(holder: CloneViewHolder, position: Int) {
        val item = getItem(position)
        val isSelected = selectedClonePackages.contains(item.entry.clonePackage)
        holder.bind(
            item = item,
            positionIndex = position,
            isSelected = isSelected,
            isSelectionMode = isSelectionMode,
            onToggleSelection = { toggleSelection(it) },
            onEnterSelection = {
                setSelectionMode(true)
                toggleSelection(it)
            }
        )
    }

    class CloneViewHolder(
        itemView: View,
        private val iconCache: LruCache<String, Drawable>,
        private val onOpenClick: (CloneHistoryStore.CloneEntry) -> Unit,
        private val onInstallClick: (CloneHistoryStore.CloneEntry) -> Unit,
        private val onUninstallClick: (CloneHistoryStore.CloneEntry) -> Unit,
        private val onRemoveClick: (CloneHistoryStore.CloneEntry) -> Unit,
        private val onCardClick: ((CloneHistoryStore.CloneEntry) -> Unit)?,
        private val onBindAccountClick: ((CloneHistoryStore.CloneEntry) -> Unit)?
    ) : RecyclerView.ViewHolder(itemView) {
        private val cardView: MaterialCardView = itemView.findViewById(R.id.card_clone_item)
        private val accentBar: View? = itemView.findViewById(R.id.view_clone_accent_bar)
        private val checkBox: MaterialCheckBox = itemView.findViewById(R.id.cb_clone_select)
        private val iconView: ImageView = itemView.findViewById(R.id.iv_clone_icon)
        private val indexBadgeView: TextView? = itemView.findViewById(R.id.tv_clone_index_badge)
        private val labelView: TextView = itemView.findViewById(R.id.tv_clone_label)
        private val pkgView: TextView = itemView.findViewById(R.id.tv_clone_package)
        private val accountChipView: View = itemView.findViewById(R.id.ll_clone_account_chip)
        private val accountIconView: ImageView = itemView.findViewById(R.id.iv_clone_account_icon)
        private val accountBadgeView: TextView = itemView.findViewById(R.id.tv_clone_account_badge)
        private val isolationBadgeView: TextView = itemView.findViewById(R.id.tv_clone_isolation_badge)
        private val launchBtn: MaterialButton = itemView.findViewById(R.id.btn_clone_launch)
        private val installBtn: MaterialButton = itemView.findViewById(R.id.btn_clone_install)
        private val uninstallBtn: MaterialButton = itemView.findViewById(R.id.btn_clone_uninstall)
        private val removeBtn: MaterialButton = itemView.findViewById(R.id.btn_clone_remove)

        fun bind(
            item: CloneItem,
            positionIndex: Int,
            isSelected: Boolean,
            isSelectionMode: Boolean,
            onToggleSelection: (String) -> Unit,
            onEnterSelection: (String) -> Unit
        ) {
            val entry = item.entry
            val isInstalled = item.isInstalled
            labelView.text = entry.cloneLabel
            pkgView.text = entry.clonePackage

            val cloneNum = CLONE_INDEX_REGEX.find(entry.clonePackage)?.groupValues?.getOrNull(1)?.toIntOrNull()
                ?: (positionIndex + 1)
            val accentColor = ACCENT_COLORS[(cloneNum - 1).coerceAtLeast(0) % ACCENT_COLORS.size]
            accentBar?.backgroundTintList = ColorStateList.valueOf(accentColor)
            indexBadgeView?.text = cloneNum.toString()
            indexBadgeView?.backgroundTintList = ColorStateList.valueOf(accentColor)

            val primaryColor = MaterialColors.getColor(
                itemView,
                androidx.appcompat.R.attr.colorPrimary,
                ContextCompat.getColor(itemView.context, R.color.cf_primary)
            )
            val outlineColor = MaterialColors.getColor(
                itemView,
                com.google.android.material.R.attr.colorOutline,
                Color.parseColor("#334155")
            )
            val mutedColor = MaterialColors.getColor(
                itemView,
                com.google.android.material.R.attr.colorOnSurfaceVariant,
                Color.parseColor("#94A3B8")
            )

            if (entry.boundEmail.isNotBlank()) {
                val batchTag = if (entry.batchNumber > 0) " · ب${entry.batchNumber}" else ""
                accountBadgeView.text = "${entry.boundEmail}$batchTag"
                accountBadgeView.setTextColor(primaryColor)
                accountIconView.imageTintList = ColorStateList.valueOf(primaryColor)
                accountBadgeView.alpha = 1.0f
            } else {
                accountBadgeView.text = "ربط حساب البوت"
                accountBadgeView.setTextColor(mutedColor)
                accountIconView.imageTintList = ColorStateList.valueOf(mutedColor)
                accountBadgeView.alpha = 0.9f
            }

            accountChipView.setOnClickListener {
                if (isSelectionMode) {
                    onToggleSelection(entry.clonePackage)
                } else {
                    onBindAccountClick?.invoke(entry)
                }
            }

            val statusLabel = when {
                !isInstalled -> "غير مثبت حالياً"
                entry.isQuarantined -> "معزول بالخلفية"
                else -> "جاهز للتشغيل"
            }
            val modelPrefix = entry.deviceModelSummary.takeIf { it.isNotBlank() }?.let { "$it · " }.orEmpty()
            isolationBadgeView.text = "$modelPrefix$statusLabel"
            isolationBadgeView.setTextColor(
                when {
                    !isInstalled -> mutedColor
                    entry.isQuarantined -> Color.parseColor("#F59E0B")
                    else -> Color.parseColor("#34D399")
                }
            )

            val iconKey = if (isInstalled) entry.clonePackage else entry.originalPackage
            val iconDrawable: Drawable? = iconCache.get(iconKey) ?: run {
                val pm = itemView.context.packageManager
                val loaded = try {
                    if (isInstalled) pm.getApplicationIcon(entry.clonePackage) else null
                } catch (_: PackageManager.NameNotFoundException) {
                    null
                } ?: try {
                    pm.getApplicationIcon(entry.originalPackage)
                } catch (_: PackageManager.NameNotFoundException) {
                    null
                }
                if (loaded != null) {
                    iconCache.put(iconKey, loaded)
                }
                loaded
            }

            if (iconDrawable != null) {
                iconView.setImageDrawable(iconDrawable)
            } else {
                iconView.setImageResource(R.drawable.ic_clones)
            }

            val hasApk = item.hasApk
            val density = itemView.resources.displayMetrics.density
            val defaultStrokePx = (1f * density).toInt().coerceAtLeast(1)
            val selectedStrokePx = (2.5f * density).toInt().coerceAtLeast(2)

            if (isSelectionMode) {
                checkBox.visibility = View.VISIBLE
                checkBox.isChecked = isSelected
                cardView.strokeWidth = if (isSelected) selectedStrokePx else defaultStrokePx
                cardView.strokeColor = if (isSelected) primaryColor else outlineColor
            } else {
                checkBox.visibility = View.GONE
                cardView.strokeWidth = defaultStrokePx
                cardView.strokeColor = outlineColor
            }

            removeBtn.visibility = if (isSelectionMode) View.GONE else View.VISIBLE
            removeBtn.setOnClickListener { onRemoveClick(entry) }

            if (isInstalled) {
                launchBtn.visibility = if (isSelectionMode) View.GONE else View.VISIBLE
                installBtn.visibility = View.GONE
                uninstallBtn.visibility = if (isSelectionMode) View.GONE else View.VISIBLE
                uninstallBtn.contentDescription = itemView.context.getString(R.string.button_uninstall)
                launchBtn.setOnClickListener { onOpenClick(entry) }
                uninstallBtn.setOnClickListener { onUninstallClick(entry) }
            } else {
                launchBtn.visibility = View.GONE
                uninstallBtn.visibility = View.GONE
                if (hasApk) {
                    installBtn.visibility = if (isSelectionMode) View.GONE else View.VISIBLE
                    installBtn.setOnClickListener { onInstallClick(entry) }
                } else {
                    installBtn.visibility = View.GONE
                }
            }

            itemView.setOnClickListener {
                if (isSelectionMode) {
                    onToggleSelection(entry.clonePackage)
                } else if (isInstalled) {
                    onCardClick?.invoke(entry)
                }
            }

            itemView.setOnLongClickListener {
                if (isSelectionMode) {
                    onToggleSelection(entry.clonePackage)
                } else {
                    onEnterSelection(entry.clonePackage)
                }
                true
            }
        }
    }

    private object Diff : DiffUtil.ItemCallback<CloneItem>() {
        override fun areItemsTheSame(
            oldItem: CloneItem,
            newItem: CloneItem
        ): Boolean = oldItem.entry.clonePackage == newItem.entry.clonePackage

        override fun areContentsTheSame(
            oldItem: CloneItem,
            newItem: CloneItem
        ): Boolean = oldItem == newItem
    }

    companion object {
        private val CLONE_INDEX_REGEX = Regex("\\.cf0*(\\d+)$")
        private val ACCENT_COLORS = intArrayOf(
            Color.parseColor("#4F46E5"),
            Color.parseColor("#10B981"),
            Color.parseColor("#E11D48"),
            Color.parseColor("#F59E0B"),
            Color.parseColor("#0EA5E9"),
            Color.parseColor("#9333EA")
        )
    }
}
