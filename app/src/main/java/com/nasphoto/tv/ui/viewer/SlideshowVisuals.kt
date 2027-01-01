/*
 * Copyright 2026 SMTM-PH and NasPhotoTV contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package com.nasphoto.tv.ui.viewer

import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.nasphoto.tv.data.SlideshowProfile
import com.nasphoto.tv.data.model.ScreensaverSettings.SlideshowTransition
import java.util.Collections
import kotlin.random.Random

/** 每轮打乱全部动画，上一轮的最后一种不能紧接着再出现。仅在准备好换片时调用 next。 */
internal class SlideshowTransitions(
    private val requested: SlideshowTransition,
    private val random: Random = Random.Default,
) {
    private val remaining = mutableListOf<SlideshowTransition>()
    private var previous: SlideshowTransition? = null

    fun next(): SlideshowTransition {
        if (requested != SlideshowTransition.RANDOM) return requested
        if (remaining.isEmpty()) {
            SlideshowTransition.entries.filterTo(remaining) {
                it != SlideshowTransition.RANDOM && it != SlideshowTransition.CUT
            }
            remaining.shuffle(random)
            if (remaining.size > 1 && remaining.first() == previous) {
                Collections.swap(remaining, 0, random.nextInt(1, remaining.size))
            }
        }
        return remaining.removeAt(0).also { previous = it }
    }
}

internal fun slideshowTransition(transition: SlideshowTransition): ContentTransform =
    when (transition) {
        SlideshowTransition.CUT -> EnterTransition.None togetherWith ExitTransition.None
        SlideshowTransition.SLIDE -> {
            val slide = tween<IntOffset>(760, easing = FastOutSlowInEasing)
            slideInHorizontally(slide) { it } togetherWith slideOutHorizontally(slide) { -it }
        }
        SlideshowTransition.LIFT -> {
            val lift = tween<IntOffset>(850, easing = FastOutSlowInEasing)
            slideInVertically(lift) { it } togetherWith
                (slideOutVertically(lift) { -it / 5 } + fadeOut(tween(780)))
        }
        SlideshowTransition.ZOOM -> {
            val pullBack = tween<Float>(950, easing = FastOutSlowInEasing)
            (scaleIn(pullBack, initialScale = 1.18f) + fadeIn(tween(620))) togetherWith
                (scaleOut(pullBack, targetScale = 0.9f) + fadeOut(tween(620)))
        }
        SlideshowTransition.SHOWCASE, SlideshowTransition.DISSOLVE, SlideshowTransition.RANDOM -> {
            val spec = tween<Float>(900, easing = FastOutSlowInEasing)
            fadeIn(spec) togetherWith fadeOut(spec)
        }
    }

@Composable
internal fun SlideshowPhotoFrame(
    frame: SlideshowProfile.Frame,
    aspectRatio: Float,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    if (frame == SlideshowProfile.Frame.NONE) {
        Box(modifier, contentAlignment = Alignment.Center) { content() }
    } else {
        Box(modifier.padding(horizontal = 24.dp, vertical = 18.dp), contentAlignment = Alignment.Center) {
            Box(
                Modifier
                    .aspectRatio(aspectRatio)
                    .border(4.dp, Color(0xFFF5F2EE))
                    .padding(4.dp)
                    .clipToBounds(),
            ) { content() }
        }
    }
}

@Composable
internal fun ShowcaseZoom(
    enabled: Boolean,
    key: Any,
    intervalMs: Int,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val scale = remember { Animatable(1f) }
    LaunchedEffect(enabled, key, intervalMs) {
        scale.snapTo(1f)
        if (enabled) scale.animateTo(1.05f, tween(intervalMs, easing = LinearEasing))
    }
    Box(
        modifier.graphicsLayer {
            scaleX = scale.value
            scaleY = scale.value
        },
        contentAlignment = Alignment.Center,
    ) { content() }
}
