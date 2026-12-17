package pl.modhub;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.minecraft.client.gui.screen.TitleScreen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import org.lwjgl.glfw.GLFW;

public class ModHubClient implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        KeyBinding key = KeyBindingHelper.registerKeyBinding(
                new KeyBinding("key.modhub.open", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_H,
                        KeyBinding.Category.create(Identifier.of("modhub", "general"))));
        ClientTickEvents.END_CLIENT_TICK.register(c -> {
            while (key.wasPressed()) c.setScreen(new ModHubScreen(c.currentScreen));
        });
        ScreenEvents.AFTER_INIT.register((c, screen, w, h) -> {
            if (screen instanceof TitleScreen)
                Screens.getButtons(screen).add(ButtonWidget.builder(Text.literal("Mod Hub"),
                        b -> c.setScreen(new ModHubScreen(screen))).dimensions(5, 5, 70, 20).build());
        });
    }
}
