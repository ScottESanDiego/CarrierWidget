package com.example.androidappbuild.widget

internal data class WidgetOverlayTextSizes(val name: Float, val detail: Float)

internal fun widgetOverlayTextSizes(compact: Boolean, mloLinkCount: Int): WidgetOverlayTextSizes =
    WidgetOverlayTextSizes(
        name = if (compact) 13f else 16f,
        detail = when {
            compact && mloLinkCount >= 3 -> 10f
            compact -> 11f
            mloLinkCount >= 3 -> 12.5f
            else -> 14f
        },
    )
