# Backup and settings transfer

Recent Enve source snapshots let you move supported settings and library connections between iOS and Android. Both devices need a version with **Backup & transfer**. Store releases can lag behind the [GitHub releases](https://github.com/opisaac9001/Enve-Book-Player/releases).

Open **Settings → Sync → Backup & transfer**. A new device can also begin from **Add a source → Import from backup**. Use the owner profile when profile permissions restrict these actions.

## Transfer over Wi-Fi

1. Connect both devices to the same Wi-Fi network and keep Enve open on each.
2. On the sending device, choose **Transfer to another device** and select what to include.
3. On the receiving device, choose **Scan to import** for the QR code, or **Enter a code** for the six-digit code.
4. Review the incoming settings and sources before restoring them.
5. Check the imported sources and sign in again wherever Enve requests it.

Saved sign-ins are optional. Only include them when transferring to a device you control, and keep the transfer code private.

## Use an encrypted backup file

Choose **Create encrypted backup**, select the settings and sources you want, and set a passphrase. Save or share the resulting file. On the other device, choose **Import backup**, open the file, unlock it, and review the contents before restoring.

Keep the passphrase separate from the backup. An encrypted file can be moved without having both devices on the same Wi-Fi.

## What moves

The import preview is the authority for what will be restored. Supported settings, library connections, optional integration settings, and eligible saved sign-ins can be included. Platform-specific settings may not have an equivalent on the other device. Some connections need a fresh login after import.

**Export settings only** saves preferences such as playback speeds, skips, sleep, and display settings. Use the encrypted backup flow when moving sources or saved sign-ins.

These are settings backups, not complete library archives. Keep your original book files and server backups separately, and download books again on the receiving device as needed. Use your configured sync services for reading and listening progress.

## If a transfer does not connect

Confirm both devices are on the same Wi-Fi, keep the sending screen open, and allow local-network access if the operating system requests it. Guest Wi-Fi, client isolation, or a VPN can prevent devices from reaching each other. You can use an encrypted file when local discovery is unavailable.

Never attach backup files, codes, passphrases, or saved sign-ins to a public bug report. See [Support](../../SUPPORT.md) for safe reporting details.
