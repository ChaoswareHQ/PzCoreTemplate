package com.example.pz;

import zombie.gameStates.MainScreenState;
import zombie.ui.TextManager;
import zombie.ui.UIFont;

public final class MainMenuHello {
    public static void onExitRenderBackground(MainScreenState screen) {
        TextManager.instance.DrawString(UIFont.Medium, 0.0, 0.0, "Hello from PzCore!", 1.0, 1.0, 1.0, 1.0);
    }
}
