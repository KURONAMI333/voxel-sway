package com.kuronami.voxelsway.client.config;

/**
 * Per-feature toggle mode. {@link #AUTO} defers to the presence of competing physics mods.
 */
public enum ToggleMode {
    AUTO,
    FORCE_ON,
    OFF
}
