package io.github.thebusybiscuit.slimefun4.core.commands.subcommands;

import javax.annotation.ParametersAreNonnullByDefault;

import org.bukkit.command.CommandSender;

import io.github.thebusybiscuit.slimefun4.core.commands.SlimefunCommand;
import io.github.thebusybiscuit.slimefun4.core.commands.SubCommand;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;

/**
 * {@link WorldsCommand} implements {@code /sf worlds reload}, which re-reads the files
 * in {@code world-settings} for every loaded world, without a restart.
 *
 * @author TheBusyBiscuit
 *
 */
class WorldsCommand extends SubCommand {

    @ParametersAreNonnullByDefault
    WorldsCommand(Slimefun plugin, SlimefunCommand cmd) {
        super(plugin, cmd, "worlds", false);
    }

    @Override
    protected String getDescription() {
        return "commands.worlds.description";
    }

    @Override
    public void onExecute(CommandSender sender, String[] args) {
        if (args.length < 2 || !"reload".equalsIgnoreCase(args[1])) {
            Slimefun.getLocalization().sendMessage(sender, "commands.worlds.usage", true);
            return;
        }

        if (!sender.hasPermission("slimefun.command.worlds")) {
            Slimefun.getLocalization().sendMessage(sender, "messages.no-permission", true);
            return;
        }

        int worlds = Slimefun.getWorldSettingsService().reload();
        Slimefun.getLocalization().sendMessage(sender, "commands.worlds.reloaded", msg -> msg.replace("%worlds%", String.valueOf(worlds)));
    }
}
