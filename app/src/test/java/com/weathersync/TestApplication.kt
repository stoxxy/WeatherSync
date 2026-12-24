package com.weathersync

import android.app.Application

// Skip Koin initialization from the production Application in Robolectric tests.
class TestApplication: Application()
