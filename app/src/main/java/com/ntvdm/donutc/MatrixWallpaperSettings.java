package com.ntvdm.donutc;

import android.os.Bundle;
import android.preference.PreferenceActivity;

public class MatrixWallpaperSettings extends PreferenceActivity {

    @Override
    @SuppressWarnings("deprecation")
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        getPreferenceManager().setSharedPreferencesName(
                MatrixWallpaperService.SHARED_PREFS_NAME);

        addPreferencesFromResource(R.xml.matrix_settings);
    }
}