EDITROOM-mc-chappy - Zero-network installer
=========================================

This installer does not invoke Eclipse p2 and does not access any update site.
It copies only the Codex feature and bundles into the target Eclipse dropins
folder.

IMPORTANT
---------
1. Close Eclipse before installation or removal.
2. Use the installer for your operating system.
3. Start Eclipse normally after installation. If the plug-in is not visible,
   start Eclipse once with -clean.

macOS
-----
  ./install-macos.command "/Applications/Eclipse.app"

Linux
-----
  ./install-linux.sh /opt/eclipse

Windows PowerShell
------------------
  powershell -ExecutionPolicy Bypass -File .\install-windows.ps1 -EclipsePath "C:\eclipse"

The installer writes:
  <Eclipse installation>/dropins/mc-chappy/eclipse/features
  <Eclipse installation>/dropins/mc-chappy/eclipse/plugins

To remove the plug-in, run the corresponding uninstall script.

Update safety
-------------
Each required plug-in, feature and notice is staged and checked against its
packaged SHA-256 before the old installation is moved. These checks detect
incomplete extraction; they do not replace checking the ZIP from its release.
The installer needs write access to Eclipse and dropins. Keep Eclipse closed.
If a machine stops mid-update, keep the .mc-chappy-install directory beside
dropins. If dropins/mc-chappy is missing, restore .mc-chappy-install/previous
to it before restarting Eclipse. Do not delete the only remaining backup.
