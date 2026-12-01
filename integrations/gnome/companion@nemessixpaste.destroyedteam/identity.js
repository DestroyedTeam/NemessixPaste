// SPDX-License-Identifier: AGPL-3.0-only
import Gio from 'gi://Gio';
import GLib from 'gi://GLib';
import {APP_EXECUTABLES, validateIdentity} from './policy.js';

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

function ancestorChain(executablePath) {
    const parts = executablePath.split('/').filter(Boolean);
    const chain = [];
    let current = '';
    for (const part of parts) {
        current += `/${part}`;
        chain.push(current);
    }
    return chain;
}

/** Never trust a process-name/desktop-ID claim. Require a root-owned installed package. */
export function trustedExecutable(executablePath = null) {
    const candidates = executablePath === null ? APP_EXECUTABLES : [executablePath];
    return candidates.some(candidate => {
        if (!APP_EXECUTABLES.includes(candidate))
            return false;
        try {
            for (const path of ancestorChain(candidate)) {
                const info = Gio.File.new_for_path(path).query_info(
                    'standard::type,unix::uid,unix::mode', Gio.FileQueryInfoFlags.NOFOLLOW_SYMLINKS, null);
                const expected = path === candidate ? Gio.FileType.REGULAR : Gio.FileType.DIRECTORY;
                if (info.get_file_type() !== expected || info.get_attribute_uint32('unix::uid') !== 0 ||
                    (info.get_attribute_uint32('unix::mode') & 0o022) !== 0)
                    return false;
            }
            return true;
        } catch {
            return false;
        }
    });
}

export async function authenticate(sender, ownUid) {
    const cred = await credentials(sender);
    const pid = cred.ProcessID;
    if (!Number.isInteger(pid) || pid < 2)
        throw new Error('Invalid caller process');
    const executable = GLib.file_read_link(`/proc/${pid}/exe`);
    return validateIdentity({sender, pid, uid: cred.UnixUserID, ownUid,
        executable, trustedExecutable: trustedExecutable(executable)});
}
