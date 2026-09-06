package com.destroyedteam.nemessixpaste.app

interface RatingPromptManager {

    fun trackAppLaunch()

    fun trackSignificantAction()

    fun checkAndShowRatingPrompt(): Boolean
}
