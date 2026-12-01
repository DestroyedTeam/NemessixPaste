// SPDX-License-Identifier: AGPL-3.0-only
// Pure policy; tested without a compositor or real keyboard injection.
export const APP_EXECUTABLES = [
    '/opt/NemessixPaste/bin/NemessixPaste',
    '/opt/nemessixpaste/bin/NemessixPaste',
];
export const APP_EXECUTABLE = APP_EXECUTABLES[0];

export function validateIdentity({sender, uid, ownUid, pid, executable, trustedExecutable}) {
    if (!/^:[0-9]+\.[0-9]+$/.test(sender) || uid !== ownUid ||
        !Number.isInteger(pid) || pid < 2 || !APP_EXECUTABLES.includes(executable) || !trustedExecutable)
        throw new Error('Caller is not the installed NemessixPaste process');
    return {sender, pid};
}

export function pasteSymbols(mode) {
    if (mode === 0)
        return [0xffe3, 0x76]; // Ctrl+V
    if (mode === 1)
        return [0xffe3, 0xffe1, 0x76]; // Ctrl+Shift+V, e.g. terminals
    throw new Error('Unsupported paste mode');
}

export function sendChord(symbols, send) {
    const pressed = [];
    let failure = null;
    try {
        for (const key of symbols) {
            pressed.push(key); // Even an uncertain failed send must be released.
            send(key, true);
        }
    } catch (error) {
        failure = error;
    } finally {
        for (const key of pressed.reverse()) {
            try {
                send(key, false);
            } catch (error) {
                failure ??= error;
            }
        }
    }
    if (failure)
        throw failure;
}

/** Single-use target-bound transactions. No focus stealing or retry after uncertain input. */
export class PasteController {
    constructor(environment) {
        this.env = environment;
        this.active = true;
        this.pending = null;
        this.running = false;
    }

    checkSession() {
        if (!this.active || !this.env.sessionAllowed())
            throw new Error('Paste unavailable outside an unlocked normal desktop session');
    }

    begin(identity, mode) {
        this.checkSession();
        pasteSymbols(mode);
        if (this.running)
            throw new Error('Paste already in progress');
        const target = this.env.target(identity.pid);
        if (!target || !this.env.targetAlive(target) || this.env.pid(target) === identity.pid)
            throw new Error('No external paste target');
        const ticket = this.env.newTicket();
        this.pending = {ticket, identity, target, mode, expires: this.env.now() + 3000};
        return ticket;
    }

    cancel(identity, ticket) {
        if (this.pending?.ticket === ticket && this.pending.identity.sender === identity.sender)
            this.pending = null;
    }

    async paste(identity, ticket) {
        const intent = this.pending;
        if (!intent || intent.ticket !== ticket || intent.identity.sender !== identity.sender ||
            intent.identity.pid !== identity.pid || this.running)
            throw new Error('Unknown paste transaction');
        this.pending = null; // Consume before any await or possible key delivery.
        this.running = true;
        try {
            let samples = 0;
            const deadline = Math.min(intent.expires, this.env.now() + 1200);
            while (this.env.now() < deadline) {
                this.checkSession();
                if (!this.env.targetAlive(intent.target))
                    throw new Error('Paste target closed');
                const focus = this.env.focus();
                if (focus && focus !== intent.target && this.env.pid(focus) !== identity.pid)
                    throw new Error('Paste target changed');
                samples = focus === intent.target && this.env.modifiersClear() ? samples + 1 : 0;
                if (samples >= 3) {
                    this.checkSession();
                    // Synchronous critical section: disable/lock callbacks cannot interleave
                    // with pressed keys; every down has a finally-protected release.
                    sendChord(pasteSymbols(intent.mode), this.env.send);
                    return true;
                }
                await this.env.sleep(25);
            }
            throw new Error('Paste target or physical modifiers did not settle');
        } finally {
            this.running = false;
        }
    }

    stop() {
        this.active = false;
        this.pending = null;
    }
}
