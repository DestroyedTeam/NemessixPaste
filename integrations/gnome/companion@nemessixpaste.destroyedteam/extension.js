// SPDX-License-Identifier: AGPL-3.0-only
import Clutter from 'gi://Clutter';
import Gio from 'gi://Gio';
import GLib from 'gi://GLib';
import Meta from 'gi://Meta';
import {Extension} from 'resource:///org/gnome/shell/extensions/extension.js';
import * as Main from 'resource:///org/gnome/shell/ui/main.js';
import {PasteController} from './policy.js';
import {authenticate} from './identity.js';

const NAME = 'com.destroyedteam.NemessixPaste.GnomeCompanion1';
const PATH = '/com/destroyedteam/NemessixPaste/GnomeCompanion1';
const XML = `<node><interface name="${NAME}">
  <method name="Connect"><arg type="u" direction="out" name="version"/></method>
  <method name="BeginPaste"><arg type="u" direction="in" name="mode"/><arg type="s" direction="out" name="ticket"/></method>
  <method name="Paste"><arg type="s" direction="in" name="ticket"/><arg type="b" direction="out" name="delivered"/></method>
  <method name="Cancel"><arg type="s" direction="in" name="ticket"/></method>
</interface></node>`;

export default class NemessixPasteCompanion extends Extension {
    enable() {
        try {
            this._enable();
        } catch (error) {
            this.disable();
            throw error;
        }
    }

    _enable() {
        this._epoch = (this._epoch ?? 0) + 1;
        this._enabled = true;
        this._timers = new Map();
        this._history = [];
        this._requestPending = false;
        this._keyboard = null; // Create only on the first authenticated, focus-checked paste.
        this._uid = Gio.File.new_for_path('/proc/self').query_info('unix::uid',
            Gio.FileQueryInfoFlags.NONE, null).get_attribute_uint32('unix::uid');
        this._controller = new PasteController({
            now: () => GLib.get_monotonic_time() / 1000,
            newTicket: () => GLib.uuid_string_random(),
            sessionAllowed: () => this._sessionAllowed(),
            focus: () => global.display.focus_window,
            pid: window => window.get_pid(),
            target: pid => this._target(pid),
            targetAlive: window => this._normalWindow(window),
            modifiersClear: () => {
                const M = Clutter.ModifierType;
                const mask = M.SHIFT_MASK | M.CONTROL_MASK | M.MOD1_MASK | M.MOD3_MASK |
                    M.MOD4_MASK | M.MOD5_MASK | M.SUPER_MASK | M.HYPER_MASK | M.META_MASK |
                    M.BUTTON1_MASK | M.BUTTON2_MASK | M.BUTTON3_MASK;
                return (global.get_pointer()[2] & mask) === 0;
            },
            sleep: ms => this._sleep(ms),
            send: (key, pressed) => {
                this._keyboard ??= Clutter.get_default_backend().get_default_seat()
                    .create_virtual_device(Clutter.InputDeviceType.KEYBOARD_DEVICE);
                this._keyboard.notify_keyval(GLib.get_monotonic_time(), key,
                    pressed ? Clutter.KeyState.PRESSED : Clutter.KeyState.RELEASED);
            },
        });
        this._focusSignal = global.display.connect('notify::focus-window', () => this._rememberFocus());
        this._rememberFocus();
        this._object = Gio.DBusExportedObject.wrapJSObject(XML, this);
        this._object.export(Gio.DBus.session, PATH);
        this._owner = Gio.bus_own_name_on_connection(Gio.DBus.session, NAME,
            Gio.BusNameOwnerFlags.NONE, null, () => this._controller?.stop());
        console.log('NemessixPaste companion enabled (protocol 1, local paste only)');
    }

    _sessionAllowed() {
        return this._enabled && Main.sessionMode.currentMode === 'user' &&
            !Main.sessionMode.isLocked && !Main.screenShield.locked &&
            !Main.overview.visible && Main.modalCount === 0;
    }

    _normalWindow(window) {
        try {
            return Boolean(window && window.get_compositor_private() && !window.minimized &&
                [Meta.WindowType.NORMAL, Meta.WindowType.DIALOG, Meta.WindowType.MODAL_DIALOG]
                    .includes(window.get_window_type()) && window.get_pid() > 1);
        } catch {
            return false; // A remembered target may have been destroyed.
        }
    }

    _rememberFocus() {
        const focus = global.display.focus_window;
        if (this._normalWindow(focus))
            this._history = [focus, ...this._history.filter(window => window !== focus)].slice(0, 8);
    }

    _target(pid) {
        const focus = global.display.focus_window;
        if (!this._normalWindow(focus))
            return null;
        if (focus.get_pid() !== pid)
            return focus;
        return this._history.find(window => this._normalWindow(window) && window.get_pid() !== pid &&
            !(window.get_wm_class() ?? '').toLowerCase().includes('nemessixpaste')) ?? null;
    }

    _sleep(ms) {
        return new Promise((resolve, reject) => {
            const id = GLib.timeout_add(GLib.PRIORITY_DEFAULT, ms, () => {
                this._timers.delete(id);
                resolve();
                return GLib.SOURCE_REMOVE;
            });
            this._timers.set(id, reject);
        });
    }

    async _invoke(invocation, type, action) {
        // Bound concurrent authentication/transactions; arbitrary callers cannot queue paste work.
        if (this._requestPending) {
            invocation.return_dbus_error(`${NAME}.Busy`, 'Companion is busy');
            return;
        }
        this._requestPending = true;
        const epoch = this._epoch;
        try {
            const identity = await authenticate(invocation.get_sender(), this._uid);
            if (!this._enabled || epoch !== this._epoch)
                throw new Error('Companion disabled or replaced');
            const result = await action(identity);
            invocation.return_value(new GLib.Variant(type, result));
        } catch (error) {
            // No clipboard text, window titles, tickets or caller-supplied strings in logs/errors.
            console.warn('NemessixPaste companion request rejected');
            invocation.return_dbus_error(`${NAME}.Rejected`, 'Paste not delivered; check desktop focus or companion availability');
        } finally {
            if (epoch === this._epoch)
                this._requestPending = false;
        }
    }

    ConnectAsync(_args, invocation) {
        this._invoke(invocation, '(u)', () => [1]);
    }

    BeginPasteAsync([mode], invocation) {
        this._invoke(invocation, '(s)', identity => [this._controller.begin(identity, mode)]);
    }

    PasteAsync([ticket], invocation) {
        this._invoke(invocation, '(b)', async identity => {
            const delivered = await this._controller.paste(identity, ticket);
            console.log('NemessixPaste companion delivered fixed paste chord');
            return [delivered];
        });
    }

    CancelAsync([ticket], invocation) {
        this._invoke(invocation, '()', identity => {
            this._controller.cancel(identity, ticket);
            return [];
        });
    }

    disable() {
        this._epoch = (this._epoch ?? 0) + 1;
        this._enabled = false;
        this._controller?.stop();
        for (const [id, reject] of this._timers ?? []) {
            GLib.Source.remove(id);
            reject(new Error('Companion disabled'));
        }
        this._timers?.clear();
        if (this._focusSignal)
            global.display.disconnect(this._focusSignal);
        this._focusSignal = null;
        this._object?.unexport();
        this._object = null;
        if (this._owner)
            Gio.bus_unown_name(this._owner);
        this._owner = null;
        this._history = [];
        this._keyboard?.run_dispose();
        this._keyboard = null;
        console.log('NemessixPaste companion disabled');
    }
}
