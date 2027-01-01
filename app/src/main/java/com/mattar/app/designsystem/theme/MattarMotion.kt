package com.mattar.app.designsystem.theme

import androidx.activity.BackEventCompat
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.InfiniteRepeatableSpec
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MotionScheme
import androidx.compose.runtime.Immutable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp

/**
 * Computed visual transform for a single predictive back gesture progress sample.
 *
 * Matches standard Android-default predictive back: subtle decelerated scale and directional
 * horizontal shift with zero corner-radius morphing, shadow morphing, or scrim flash.
 */
data class PredictiveBackVisualState(
    val isActive: Boolean,
    val scale: Float,
    val translationXDp: Dp,
)

/**
 * Centralized motion tokens in `designsystem/theme/` for continuous ambient loops,
 * predictive back visual treatment, and non-composable gesture physics that cannot read
 * `MaterialTheme.motionScheme` directly.
 */
object MattarMotion {
    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
    private val expressiveScheme: MotionScheme = MotionScheme.expressive()

    @Immutable
    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
    private object ReducedMotionScheme : MotionScheme {
        override fun <T> defaultSpatialSpec(): FiniteAnimationSpec<T> = snap()

        override fun <T> fastSpatialSpec(): FiniteAnimationSpec<T> = snap()

        override fun <T> slowSpatialSpec(): FiniteAnimationSpec<T> = snap()

        override fun <T> defaultEffectsSpec(): FiniteAnimationSpec<T> = snap()

        override fun <T> fastEffectsSpec(): FiniteAnimationSpec<T> = snap()

        override fun <T> slowEffectsSpec(): FiniteAnimationSpec<T> = snap()
    }

    /**
     * Reduced-motion [MotionScheme] returning [snap] for spatial and effects specs so Material 3
     * Expressive components and theme motion consumers avoid spatial springs and bounce.
     */
    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
    val reducedMotionScheme: MotionScheme = ReducedMotionScheme

    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
    fun motionScheme(reducedMotion: Boolean): MotionScheme =
        if (reducedMotion) reducedMotionScheme else expressiveScheme

    const val SkeletonStaticAlpha: Float = 0.55f

    fun shimmerSpec(): InfiniteRepeatableSpec<Float> = infiniteRepeatable(
        animation = tween(durationMillis = 850, easing = LinearEasing),
        repeatMode = RepeatMode.Reverse,
    )

    fun <T> defaultSpatialSpec(): FiniteAnimationSpec<T> = expressiveScheme.defaultSpatialSpec()

    fun <T> fastSpatialSpec(): FiniteAnimationSpec<T> = expressiveScheme.fastSpatialSpec()

    fun enter(reducedMotion: Boolean, normal: EnterTransition): EnterTransition =
        if (reducedMotion) EnterTransition.None else normal

    fun exit(reducedMotion: Boolean, normal: ExitTransition): ExitTransition =
        if (reducedMotion) ExitTransition.None else normal

    fun fadeContentTransform(
        reducedMotion: Boolean,
        fadeSpec: FiniteAnimationSpec<Float>,
    ): ContentTransform = if (reducedMotion) {
        EnterTransition.None togetherWith ExitTransition.None
    } else {
        fadeIn(animationSpec = fadeSpec) togetherWith fadeOut(animationSpec = fadeSpec)
    }

    /**
     * Standard Android-default predictive back tokens shared across `NavHost` routes,
     * `PredictiveBackContainer` overlays, and `MattarFullScreenDialog` surfaces.
     */
    object PredictiveBack {
        const val ActiveThreshold: Float = 0.001f

        /** Standard Android / Material 3 predictive back decelerate easing curve. */
        val Easing: Easing = CubicBezierEasing(0.1f, 0.1f, 0f, 1f)

        /** Subtle horizontal parallax fraction for underlying NavHost routes. */
        const val EnterParallaxFraction: Float = 0.25f

        /** Subtle horizontal shift for non-route predictive back feedback (mode exit, etc.). */
        val ContainerMaxTranslation: Dp = 28.dp

        const val TransitionDurationMillis: Int = 300
        const val CancelDurationMillis: Int = 200
        const val TabFadeDurationMillis: Int = 200

        fun transitionOffsetSpec(): FiniteAnimationSpec<IntOffset> = tween(
            durationMillis = TransitionDurationMillis,
            easing = Easing,
        )

        fun cancelSpec(): FiniteAnimationSpec<Float> = tween(
            durationMillis = CancelDurationMillis,
            easing = Easing,
        )

        fun tabFadeSpec(): FiniteAnimationSpec<Float> = tween(
            durationMillis = TabFadeDurationMillis,
            easing = Easing,
        )

        fun enterTransition(reducedMotion: Boolean = false): EnterTransition =
            if (reducedMotion) {
                EnterTransition.None
            } else {
                slideInHorizontally(
                    initialOffsetX = { it },
                    animationSpec = transitionOffsetSpec(),
                )
            }

        fun exitTransition(reducedMotion: Boolean = false): ExitTransition =
            if (reducedMotion) {
                ExitTransition.None
            } else {
                slideOutHorizontally(
                    targetOffsetX = { -(it * EnterParallaxFraction).toInt() },
                    animationSpec = transitionOffsetSpec(),
                )
            }

        fun popEnterTransition(reducedMotion: Boolean = false): EnterTransition =
            if (reducedMotion) {
                EnterTransition.None
            } else {
                slideInHorizontally(
                    initialOffsetX = { -(it * EnterParallaxFraction).toInt() },
                    animationSpec = transitionOffsetSpec(),
                )
            }

        fun popExitTransition(reducedMotion: Boolean = false): ExitTransition =
            if (reducedMotion) {
                ExitTransition.None
            } else {
                slideOutHorizontally(
                    targetOffsetX = { it },
                    animationSpec = transitionOffsetSpec(),
                )
            }

        fun tabEnterTransition(reducedMotion: Boolean = false): EnterTransition =
            if (reducedMotion) EnterTransition.None else fadeIn(animationSpec = tabFadeSpec())

        fun tabExitTransition(reducedMotion: Boolean = false): ExitTransition =
            if (reducedMotion) ExitTransition.None else fadeOut(animationSpec = tabFadeSpec())
    }

    /**
     * Computes the Android-default predictive back visual transform for a given gesture [progress]
     * in `[0, 1]` and [swipeEdge] ([BackEventCompat.EDGE_LEFT] or [BackEventCompat.EDGE_RIGHT]).
     */
    fun predictiveBackVisualState(
        progress: Float,
        swipeEdge: Int = BackEventCompat.EDGE_LEFT,
    ): PredictiveBackVisualState {
        val clamped = progress.coerceIn(0f, 1f)
        if (clamped <= PredictiveBack.ActiveThreshold) {
            return PredictiveBackVisualState(
                isActive = false,
                scale = 1f,
                translationXDp = 0.dp,
            )
        }
        val eased = PredictiveBack.Easing.transform(clamped)
        val direction = if (swipeEdge == BackEventCompat.EDGE_LEFT) 1f else -1f
        val translationXDp = PredictiveBack.ContainerMaxTranslation * (direction * eased)
        return PredictiveBackVisualState(
            isActive = true,
            scale = 1f,
            translationXDp = translationXDp,
        )
    }

    val scannerWashSweepSpec: InfiniteRepeatableSpec<Float> = infiniteRepeatable(
        animation = tween(durationMillis = 1850, easing = LinearEasing),
        repeatMode = RepeatMode.Reverse,
    )

    val scannerAutoRingSpec: InfiniteRepeatableSpec<Float> = infiniteRepeatable(
        animation = tween(durationMillis = 2200, easing = LinearEasing),
        repeatMode = RepeatMode.Restart,
    )
}
