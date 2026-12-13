package com.msb.browser.ui

import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.msb.browser.R
import com.msb.browser.model.SessionColors
import com.msb.browser.model.TabSession
import com.msb.browser.model.Workspace

class TopTabAdapter(
    private val onSelect: (TabSession) -> Unit,
    private val onClose: (TabSession) -> Unit
) : RecyclerView.Adapter<TopTabAdapter.VH>() {

    private var items: List<TabSession> = emptyList()
    private var activeTabId: String? = null

    fun submit(list: List<TabSession>, activeId: String?) {
        items = list
        activeTabId = activeId
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context).inflate(R.layout.item_top_tab, parent, false)
        return VH(v)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val tab = items[position]
        val isActive = tab.tabId == activeTabId
        val tabColor = SessionColors.colorInt(tab.colorIndex)

        holder.title.text = tab.title.ifBlank { "New Tab" }
        val bg = GradientDrawable().apply {
            cornerRadii = floatArrayOf(18f, 18f, 18f, 18f, 0f, 0f, 0f, 0f)
            setColor(if (isActive) tabColor else 0xFF2A2A3E.toInt())
        }
        holder.root.background = bg

        val dot = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(if (isActive) 0xFF1E1E2E.toInt() else tabColor)
        }
        holder.dot.background = dot

        holder.title.setTextColor(if (isActive) 0xFF1E1E2E.toInt() else 0xFFA6ADC8.toInt())
        holder.title.setTypeface(null, if (isActive) Typeface.BOLD else Typeface.NORMAL)
        holder.btnClose.setTextColor(if (isActive) 0xFF1E1E2E.toInt() else 0xFFA6ADC8.toInt())

        holder.root.setOnClickListener { onSelect(tab) }
        holder.btnClose.setOnClickListener { onClose(tab) }
    }

    override fun getItemCount(): Int = items.size

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val root: View = v.findViewById(R.id.topTabRoot)
        val dot: View = v.findViewById(R.id.viewTopTabDot)
        val title: TextView = v.findViewById(R.id.tvTopTabTitle)
        val btnClose: TextView = v.findViewById(R.id.btnCloseTopTab)
    }
}

sealed class SidebarNode {
    data class WsHeader(val workspace: Workspace, val expanded: Boolean, val canDelete: Boolean) : SidebarNode()
    data class TabItem(val tab: TabSession) : SidebarNode()
}

class SidebarTreeAdapter(
    private val onToggleWorkspace: (Workspace) -> Unit,
    private val onDeleteWorkspace: (Workspace) -> Unit,
    private val onSelectTab: (TabSession) -> Unit,
    private val onCloseTab: (TabSession) -> Unit
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private val nodes = mutableListOf<SidebarNode>()
    private val collapsedWsIds = mutableSetOf<String>()
    private var activeWorkspaceId: String = ""
    private var activeTabId: String? = null

    fun submit(workspaces: List<Workspace>, allTabs: List<TabSession>, activeWsId: String, activeTab: String?) {
        activeWorkspaceId = activeWsId
        activeTabId = activeTab
        nodes.clear()
        val tabMap = allTabs.associateBy { it.tabId }
        val canDelete = workspaces.size > 1
        for (ws in workspaces) {
            val expanded = !collapsedWsIds.contains(ws.id)
            nodes.add(SidebarNode.WsHeader(ws, expanded, canDelete))
            if (expanded) {
                for (tid in ws.tabOrder) {
                    val t = tabMap[tid] ?: continue
                    nodes.add(SidebarNode.TabItem(t))
                }
            }
        }
        notifyDataSetChanged()
    }

    fun toggleCollapse(wsId: String) {
        if (collapsedWsIds.contains(wsId)) collapsedWsIds.remove(wsId) else collapsedWsIds.add(wsId)
    }

    override fun getItemViewType(position: Int): Int = when (nodes[position]) {
        is SidebarNode.WsHeader -> 0
        is SidebarNode.TabItem -> 1
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return if (viewType == 0) {
            WsVH(inflater.inflate(R.layout.item_workspace, parent, false))
        } else {
            TabVH(inflater.inflate(R.layout.item_tab, parent, false))
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val node = nodes[position]) {
            is SidebarNode.WsHeader -> {
                val h = holder as WsVH
                val ws = node.workspace
                val isActiveWs = ws.id == activeWorkspaceId
                h.arrow.text = if (node.expanded) "▾" else "▸"
                h.name.text = ws.name
                h.name.setTextColor(if (isActiveWs) 0xFFFAB387.toInt() else 0xFFCDD6F4.toInt())
                h.count.text = ws.tabOrder.size.toString()
                h.count.background = GradientDrawable().apply {
                    cornerRadius = 18f
                    setColor(if (isActiveWs) 0xFF313244.toInt() else 0xFF232334.toInt())
                }
                h.itemView.setBackgroundColor(if (isActiveWs) 0x1AFAB387 else 0x00000000)
                h.btnDelete.visibility = if (node.canDelete) View.VISIBLE else View.GONE
                h.itemView.setOnClickListener { onToggleWorkspace(ws) }
                h.btnDelete.setOnClickListener { onDeleteWorkspace(ws) }
            }
            is SidebarNode.TabItem -> {
                val h = holder as TabVH
                val tab = node.tab
                val isActive = tab.tabId == activeTabId
                h.title.text = tab.title.ifBlank { tab.url }
                h.title.setTextColor(if (isActive) 0xFFCDD6F4.toInt() else 0xFFA6ADC8.toInt())
                h.title.setTypeface(null, if (isActive) Typeface.BOLD else Typeface.NORMAL)

                if (tab.email.isNotBlank()) {
                    h.subtitle.visibility = View.VISIBLE
                    h.subtitle.text = "#${tab.sessionNum} • ${tab.email}"
                } else {
                    h.subtitle.visibility = View.GONE
                }

                h.dot.background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(SessionColors.colorInt(tab.colorIndex))
                }
                h.itemView.setBackgroundColor(if (isActive) 0xFF2A2A3E.toInt() else 0x00000000)
                h.itemView.setOnClickListener { onSelectTab(tab) }
                h.btnClose.setOnClickListener { onCloseTab(tab) }
            }
        }
    }

    override fun getItemCount(): Int = nodes.size

    class WsVH(v: View) : RecyclerView.ViewHolder(v) {
        val arrow: TextView = v.findViewById(R.id.tvWsArrow)
        val name: TextView = v.findViewById(R.id.tvWorkspaceName)
        val count: TextView = v.findViewById(R.id.tvWsCount)
        val btnDelete: ImageButton = v.findViewById(R.id.btnDeleteWorkspace)
    }

    class TabVH(v: View) : RecyclerView.ViewHolder(v) {
        val dot: View = v.findViewById(R.id.viewSessionDot)
        val title: TextView = v.findViewById(R.id.tvTabTitle)
        val subtitle: TextView = v.findViewById(R.id.tvTabSubtitle)
        val btnClose: ImageButton = v.findViewById(R.id.btnCloseTab)
    }
}
