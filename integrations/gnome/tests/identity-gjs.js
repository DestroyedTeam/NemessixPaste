// Read-only native GJS/D-Bus smoke. Does not load the extension or create a virtual keyboard.
import Gio from 'gi://Gio';
import {authenticate, credentials, trustedExecutable}
    from '../companion@nemessixpaste.destroyedteam/identity.js';

const sender = Gio.DBus.session.unique_name;
const cred = await credentials(sender);
if (!Number.isInteger(cred.ProcessID) || !Number.isInteger(cred.UnixUserID))
    throw new Error('Unexpected native D-Bus credential types');
let denied = false;
try {
    await authenticate(sender, cred.UnixUserID);
} catch {
    denied = true;
}
if (!denied)
    throw new Error('Standalone GJS must not be authorized as NemessixPaste');
print(JSON.stringify({credentialsReadable: true, unrelatedProcessRejected: denied,
    installedExecutableProtected: trustedExecutable(), virtualKeyboardCreated: false}));
