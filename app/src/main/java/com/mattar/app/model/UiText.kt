package com.mattar.app.model

import android.content.Context
import android.content.res.Resources
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource

/**
 * Typed abstraction for user-facing copy that can originate from Android string resources,
 * quantity/plural resources, or dynamic runtime text produced outside the UI layer.
 *
 * Nested [UiText] instances inside [StringResource.args] or [PluralResource.args] are resolved
 * recursively so callers can compose localized plurals inside larger format strings.
 */
sealed interface UiText {
    data class StringResource(
        @param:StringRes val resId: Int,
        val args: List<Any> = emptyList(),
    ) : UiText {
        constructor(@StringRes resId: Int, vararg args: Any) : this(resId, args.toList())
    }

    data class PluralResource(
        @param:PluralsRes val resId: Int,
        val quantity: Int,
        val args: List<Any> = listOf(quantity),
    ) : UiText {
        constructor(
            @PluralsRes resId: Int,
            quantity: Int,
            vararg args: Any,
        ) : this(resId, quantity, args.toList())
    }

    data class DynamicString(
        val value: String,
    ) : UiText

    fun asString(context: Context): String = asString(context.resources)

    fun asString(resources: Resources): String = when (this) {
        is DynamicString -> value
        is StringResource -> if (args.isEmpty()) {
            resources.getString(resId)
        } else {
            val resolved = Array(args.size) { idx ->
                val arg = args[idx]
                if (arg is UiText) arg.asString(resources) else arg
            }
            resources.getString(resId, *resolved)
        }
        is PluralResource -> if (args.isEmpty()) {
            resources.getQuantityString(resId, quantity)
        } else {
            val resolved = Array(args.size) { idx ->
                val arg = args[idx]
                if (arg is UiText) arg.asString(resources) else arg
            }
            resources.getQuantityString(resId, quantity, *resolved)
        }
    }

    @Composable
    @ReadOnlyComposable
    fun asString(): String = when (this) {
        is DynamicString -> value
        is StringResource -> if (args.isEmpty()) {
            stringResource(resId)
        } else {
            val resolved = Array(args.size) { idx ->
                val arg = args[idx]
                if (arg is UiText) arg.asString() else arg
            }
            stringResource(resId, *resolved)
        }
        is PluralResource -> if (args.isEmpty()) {
            pluralStringResource(resId, quantity)
        } else {
            val resolved = Array(args.size) { idx ->
                val arg = args[idx]
                if (arg is UiText) arg.asString() else arg
            }
            pluralStringResource(resId, quantity, *resolved)
        }
    }

    companion object {
        fun res(@StringRes resId: Int, vararg args: Any): UiText =
            StringResource(resId, args.toList())

        fun plural(@PluralsRes resId: Int, quantity: Int, vararg args: Any): UiText =
            PluralResource(
                resId = resId,
                quantity = quantity,
                args = if (args.isEmpty()) listOf(quantity) else args.toList(),
            )

        fun dynamic(value: String): UiText = DynamicString(value)
    }
}
