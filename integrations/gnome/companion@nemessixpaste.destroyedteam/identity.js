// SPDX-License-Identifier: AGPL-3.0-only
import Gio from 'gi://Gio';
import GLib from 'gi://GLib';
import {APP_EXECUTABLE, validateIdentity} from './policy.js';

export function credentials(sender) {
    return new Promise((resolve, reject) => {
        Gio.DBus.session.call('org.freedesktop.DBus', '/org/freedesktop/DBus',
            'org.freedesktop.DBus', 'GetConnectionCredentials', new GLib.Variant('(s)', [sender]),
            null, Gio.DBusCallFlags.NO_AUTO_START, 1000, null, (bus, result) => {
                try {
                    resolve(bus.call_finish(result).recursiveUnpack()[0]);
                } catch (error) {
                    reject(error);
                }
            });
    });
}

/** Never trust a process-name/desktop-ID claim. Require the root-owned installed package. */
export function trustedExecutable() {
    for (const path of ['/opt', '/opt/NemessixPaste', '/opt/NemessixPaste/bin', APP_EXECUTABLE]) {
        const info = Gio.File.new_for_path(path).query_info(
            'standard::type,unix::uid,unix::mode', Gio.FileQueryInfoFlags.NOFOLLOW_SYMLINKS, null);
        const expected = path === APP_EXECUTABLE ? Gio.FileType.REGULAR : Gio.FileType.DIRECTORY;
        if (info.get_file_type() !== expected || info.get_attribute_uint32('unix::uid') !== 0 ||
            (info.get_attribute_uint32('unix::mode') & 0o022) !== 0)
            return false;
    }
    return true;
}

export async function authenticate(sender, ownUid) {
    const cred = await credentials(sender);
    const pid = cred.ProcessID;
    if (!Number.isInteger(pid) || pid < 2)
        throw new Error('Invalid caller process');
    return validateIdentity({sender, pid, uid: cred.UnixUserID, ownUid,
        executable: GLib.file_read_link(`/proc/${pid}/exe`), trustedExecutable: trustedExecutable()});
}
