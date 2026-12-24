package com.nova.assistant

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

/**
 * Immutable chat thread message item with stable ID for smooth RecyclerView DiffUtil updates.
 * Named ThreadMessage to avoid colliding with NovaNotificationListener.ChatMessage.
 */
data class ThreadMessage(
    val id: Long = nextId(),
    val isUser: Boolean,
    val text: String,
    val modelTag: String = "",
    val timestampMs: Long = System.currentTimeMillis(),
    val isVoice: Boolean = false
) {
    companion object {
        private val seq = AtomicLong(1L)
        fun nextId(): Long = seq.getAndIncrement()
    }
}

/**
 * High-performance 60fps Editorial Chat Thread RecyclerView Adapter (Nova v17.0).
 * - Replaces full LinearLayout.removeAllViews() rebuilds with DiffUtil + partial streaming payloads.
 * - Renders Markdown (bold, italic, inline code, headings, bullets) and fenced code cards with 1-tap Copy.
 * - Preserves exact Stitch Editorial palette, typography, numbered takeaways, and Listen/Copy actions.
 */
class ChatThreadAdapter(
    private val onSpeakClick: (String) -> Unit
) : ListAdapter<ThreadMessage, RecyclerView.ViewHolder>(DIFF) {

    companion object {
        private const val TYPE_USER = 1
        private const val TYPE_NOVA = 2
        private const val PAYLOAD_STREAM_TEXT = "stream_text"

        private val DIFF = object : DiffUtil.ItemCallback<ThreadMessage>() {
            override fun areItemsTheSame(oldItem: ThreadMessage, newItem: ThreadMessage): Boolean =
                oldItem.id == newItem.id

            override fun areContentsTheSame(oldItem: ThreadMessage, newItem: ThreadMessage): Boolean =
                oldItem == newItem

            override fun getChangePayload(oldItem: ThreadMessage, newItem: ThreadMessage): Any? {
                return if (!oldItem.isUser && !newItem.isUser && oldItem.modelTag == newItem.modelTag && oldItem.text != newItem.text) {
                    PAYLOAD_STREAM_TEXT
                } else null
            }
        }
    }

    private val animatedIds = HashSet<Long>()

    override fun getItemViewType(position: Int): Int =
        if (getItem(position).isUser) TYPE_USER else TYPE_NOVA

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val ctx = parent.context
        val density = ctx.resources.displayMetrics.density
        val interFont = runCatching { ResourcesCompat.getFont(ctx, R.font.inter) }.getOrNull()

        return if (viewType == TYPE_USER) {
            val outer = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = (14 * density).toInt()
                }
            }
            val bubble = TextView(ctx).apply {
                textSize = 14.5f
                typeface = interFont ?: Typeface.SANS_SERIF
                setTextColor(ContextCompat.getColor(ctx, R.color.nova_on_charcoal))
                setBackgroundResource(R.drawable.bg_bubble_user)
                val p = (14 * density).toInt()
                setPadding(p, p, p, p)
                maxWidth = (ctx.resources.displayMetrics.widthPixels * 0.78f).toInt()
                setTextIsSelectable(true)
            }
            outer.addView(bubble)
            UserVH(outer, bubble)
        } else {
            val wrapper = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = (16 * density).toInt()
                }
            }
            val dateTv = TextView(ctx).apply {
                textSize = 11.5f
                typeface = interFont ?: Typeface.SANS_SERIF
                setTextColor(ContextCompat.getColor(ctx, R.color.nova_on_surface_variant))
                gravity = Gravity.CENTER
                setPadding(0, 0, 0, (10 * density).toInt())
                visibility = View.GONE
            }
            wrapper.addView(dateTv)

            val outer = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundResource(R.drawable.bg_bubble_nova)
                val p = (16 * density).toInt()
                setPadding(p, p, p, p)
                layoutParams = LinearLayout.LayoutParams(
                    (ctx.resources.displayMetrics.widthPixels * 0.88f).toInt(),
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            }
            val hdr = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, 0, 0, (8 * density).toInt())
            }
            val titleTv = TextView(ctx).apply {
                text = "Nova"
                textSize = 12f
                setTypeface(interFont ?: Typeface.SANS_SERIF, Typeface.BOLD)
                setTextColor(ContextCompat.getColor(ctx, R.color.nova_primary))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val modelTv = TextView(ctx).apply {
                textSize = 11.5f
                typeface = interFont ?: Typeface.SANS_SERIF
                setTextColor(ContextCompat.getColor(ctx, R.color.nova_on_surface_variant))
            }
            hdr.addView(titleTv)
            hdr.addView(modelTv)
            outer.addView(hdr)

            outer.addView(View(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    (1 * density).toInt().coerceAtLeast(1)
                ).apply { bottomMargin = (10 * density).toInt() }
                setBackgroundColor(ContextCompat.getColor(ctx, R.color.nova_outline_variant))
            })

            val contentHost = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            }
            outer.addView(contentHost)

            val actionsRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END
                setPadding(0, (10 * density).toInt(), 0, 0)
            }
            val speakBtn = TextView(ctx).apply {
                text = "Listen"
                textSize = 11.5f
                setTypeface(interFont ?: Typeface.SANS_SERIF, Typeface.BOLD)
                setTextColor(ContextCompat.getColor(ctx, R.color.nova_primary))
                setPadding((8 * density).toInt(), (4 * density).toInt(), (10 * density).toInt(), (2 * density).toInt())
                isClickable = true
            }
            EditorialMotion.attachSpringPress(speakBtn)
            val copyBtn = TextView(ctx).apply {
                text = "Copy"
                textSize = 11.5f
                setTypeface(interFont ?: Typeface.SANS_SERIF, Typeface.BOLD)
                setTextColor(ContextCompat.getColor(ctx, R.color.nova_on_surface_variant))
                setPadding((8 * density).toInt(), (4 * density).toInt(), 0, (2 * density).toInt())
                isClickable = true
            }
            EditorialMotion.attachSpringPress(copyBtn)
            actionsRow.addView(speakBtn)
            actionsRow.addView(copyBtn)
            outer.addView(actionsRow)

            wrapper.addView(outer)
            NovaVH(wrapper, dateTv, modelTv, contentHost, actionsRow, speakBtn, copyBtn, interFont)
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        bindInternal(holder, getItem(position), position, streamOnly = false)
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int, payloads: MutableList<Any>) {
        if (payloads.contains(PAYLOAD_STREAM_TEXT) && holder is NovaVH) {
            bindInternal(holder, getItem(position), position, streamOnly = true)
        } else {
            super.onBindViewHolder(holder, position, payloads)
        }
    }

    private fun bindInternal(holder: RecyclerView.ViewHolder, msg: ThreadMessage, position: Int, streamOnly: Boolean) {
        if (holder is UserVH) {
            holder.bubble.text = msg.text
            if (animatedIds.add(msg.id)) {
                EditorialMotion.animateRowEntrance(holder.itemView, 0)
            }
            return
        }
        val vh = holder as NovaVH
        val ctx = vh.itemView.context
        val density = ctx.resources.displayMetrics.density

        if (position == 0) {
            val timeFmt = SimpleDateFormat("hh:mm a", Locale.US)
            vh.dateTv.text = "Today · ${timeFmt.format(Date(msg.timestampMs))}"
            vh.dateTv.visibility = View.VISIBLE
        } else {
            vh.dateTv.visibility = View.GONE
        }

        vh.modelTv.text = msg.modelTag.ifEmpty { NovaState.activeAgent }

        // Fast-path during live token streaming to avoid view churn
        if (streamOnly && vh.contentHost.childCount == 1 && vh.contentHost.getChildAt(0) is TextView && !msg.text.contains("```")) {
            val tv = vh.contentHost.getChildAt(0) as TextView
            tv.text = MarkdownFormatter.formatProse(msg.text, Color.argb(26, 44, 59, 49))
        } else {
            renderRichContent(ctx, vh.contentHost, msg.text, vh.interFont, density)
        }

        if (msg.text == "Thinking...") {
            vh.actionsRow.visibility = View.GONE
        } else {
            vh.actionsRow.visibility = View.VISIBLE
            vh.speakBtn.setOnClickListener {
                onSpeakClick(MarkdownFormatter.stripForSpeech(msg.text))
            }
            vh.copyBtn.setOnClickListener {
                val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("nova_reply", msg.text))
                Toast.makeText(ctx, "Copied", Toast.LENGTH_SHORT).show()
            }
        }

        if (!streamOnly && animatedIds.add(msg.id)) {
            EditorialMotion.animateRowEntrance(vh.itemView, 0)
        }
    }

    private fun renderRichContent(
        ctx: Context,
        host: LinearLayout,
        text: String,
        interFont: Typeface?,
        density: Float
    ) {
        host.removeAllViews()
        val inlineCodeBg = Color.argb(26, 44, 59, 49)
        val segments = MarkdownFormatter.splitSegments(text)

        segments.forEachIndexed { segIdx, seg ->
            when (seg) {
                is MarkdownFormatter.MdSegment.Prose -> {
                    val lines = seg.text.lines()
                    val numbered = lines.filter { Regex("^\\d{1,2}[.)]\\s+.+").matches(it.trim()) }
                    val introLines = if (numbered.size >= 2) {
                        lines.takeWhile { !Regex("^\\d{1,2}[.)]\\s+.+").matches(it.trim()) }.joinToString("\n").trim()
                    } else seg.text

                    if (introLines.isNotBlank() || numbered.size < 2) {
                        host.addView(TextView(ctx).apply {
                            this.text = MarkdownFormatter.formatProse(introLines.ifBlank { seg.text }, inlineCodeBg)
                            textSize = 14.5f
                            lineHeight = (21 * density).toInt()
                            typeface = interFont ?: Typeface.SANS_SERIF
                            setTextColor(ContextCompat.getColor(ctx, R.color.nova_on_surface))
                            setTextIsSelectable(true)
                            if (segIdx > 0) setPadding(0, (8 * density).toInt(), 0, 0)
                        })
                    }

                    if (numbered.size >= 2) {
                        numbered.forEachIndexed { nIdx, item ->
                            host.addView(View(ctx).apply {
                                layoutParams = LinearLayout.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    (1 * density).toInt().coerceAtLeast(1)
                                ).apply {
                                    topMargin = (8 * density).toInt()
                                    bottomMargin = (8 * density).toInt()
                                }
                                setBackgroundColor(ContextCompat.getColor(ctx, R.color.nova_outline_variant))
                            })
                            val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
                            row.addView(TextView(ctx).apply {
                                this.text = String.format(Locale.US, "%02d", nIdx + 1)
                                textSize = 12f
                                setTypeface(interFont ?: Typeface.SANS_SERIF, Typeface.BOLD)
                                setTextColor(ContextCompat.getColor(ctx, R.color.nova_primary))
                                setPadding(0, 0, (10 * density).toInt(), 0)
                            })
                            row.addView(TextView(ctx).apply {
                                this.text = MarkdownFormatter.formatProse(
                                    item.trim().replaceFirst(Regex("^\\d{1,2}[.)]\\s+"), ""),
                                    inlineCodeBg
                                )
                                textSize = 13.5f
                                typeface = interFont ?: Typeface.SANS_SERIF
                                setTextColor(ContextCompat.getColor(ctx, R.color.nova_on_surface))
                                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                            })
                            host.addView(row)
                        }
                    }
                }

                is MarkdownFormatter.MdSegment.CodeBlock -> {
                    val card = LinearLayout(ctx).apply {
                        orientation = LinearLayout.VERTICAL
                        background = GradientDrawable().apply {
                            setColor(Color.parseColor("#1E1E1D"))
                            cornerRadius = 10f * density
                        }
                        val pad = (12 * density).toInt()
                        setPadding(pad, (8 * density).toInt(), pad, pad)
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply {
                            topMargin = (10 * density).toInt()
                            bottomMargin = (6 * density).toInt()
                        }
                    }
                    val codeHdr = LinearLayout(ctx).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(0, 0, 0, (6 * density).toInt())
                    }
                    codeHdr.addView(TextView(ctx).apply {
                        this.text = seg.language.uppercase(Locale.US)
                        textSize = 10.5f
                        setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
                        setTextColor(Color.parseColor("#A8B5AD"))
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    })
                    val copyCodeBtn = TextView(ctx).apply {
                        this.text = "Copy Code"
                        textSize = 11f
                        setTypeface(interFont ?: Typeface.SANS_SERIF, Typeface.BOLD)
                        setTextColor(Color.parseColor("#E8E6E1"))
                        isClickable = true
                        setOnClickListener {
                            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText("nova_code", seg.code))
                            Toast.makeText(ctx, "Code copied", Toast.LENGTH_SHORT).show()
                        }
                    }
                    codeHdr.addView(copyCodeBtn)
                    card.addView(codeHdr)

                    val hScroll = HorizontalScrollView(ctx).apply {
                        isHorizontalScrollBarEnabled = false
                    }
                    hScroll.addView(TextView(ctx).apply {
                        this.text = seg.code
                        textSize = 12.5f
                        typeface = Typeface.MONOSPACE
                        setTextColor(Color.parseColor("#F4F2ED"))
                        setTextIsSelectable(true)
                    })
                    card.addView(hScroll)
                    host.addView(card)
                }
            }
        }
    }

    private class UserVH(
        view: View,
        val bubble: TextView
    ) : RecyclerView.ViewHolder(view)

    private class NovaVH(
        view: View,
        val dateTv: TextView,
        val modelTv: TextView,
        val contentHost: LinearLayout,
        val actionsRow: LinearLayout,
        val speakBtn: TextView,
        val copyBtn: TextView,
        val interFont: Typeface?
    ) : RecyclerView.ViewHolder(view)
}
