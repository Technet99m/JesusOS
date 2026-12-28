// Runs in the phone's own T3 client while the card shows one conversation in it. The card has its
// own title, message field and status, so the client's are hidden. The page can only read: a stray
// tap in a card over another app must never approve, send or change anything.
(() => {
    if (window.josReply) return;
    const READS =
        /^(subscribe\w*|\w+\.(subscribe|get|list|read|search|lookUp|load)\w*|assets\.createUrl|server\.probe|peerLinks\.(names|threadItem|threadHistoryPage))$/;
    const blocked = [];
    const allowed = message => {
        if (message._tag !== 'Request' || READS.test(message.tag)) return true;
        if (blocked.length < 50) blocked.push(message.tag);
        return false;
    };
    let socket;
    const send = WebSocket.prototype.send;
    WebSocket.prototype.send = function (data) {
        if (new URL(this.url).host === location.host) socket = this;
        let messages;
        try {
            messages = JSON.parse(data);
        } catch (unknown) {
            return;
        }
        const passed = [].concat(messages).filter(allowed);
        if (passed.length)
            send.call(this, JSON.stringify(Array.isArray(messages) ? passed : passed[0]));
    };

    // The title and message field, of an own thread and of a linked machine's read-only one.
    const OWN =
        '[data-chat-header], [data-chat-composer-overlay], [data-chat-canvas] > header, .chat-composer-lane';

    // Markers of the client itself. Icons stand for actions that need its message field, its
    // panels or a download, none of which exist here.
    const style = document.createElement('style');
    style.textContent = `
        ${OWN}, [data-sidebar-control],
        [data-workspace-titlebar-controls], [data-slot=sidebar],
        :is([data-v2-item-type=approval_request], [data-v2-item-type=user_input_request],
            [data-v2-item-type=secret_request]) :is(button, input, textarea, select),
        :is([data-timeline-root], [role=dialog]) button:has(> svg:is(.lucide-pencil, .lucide-link,
            .lucide-git-fork, .lucide-reply, .lucide-message-square-plus, .lucide-download,
            .lucide-panel-right, .lucide-external-link))
        { display: none !important; }
        html.dark[data-theme-id=jesusos] { --background: CARD_COLOR !important; }`;
    document.documentElement.append(style);

    // The client fades out this much at the top of the list.
    const FADE = 24;
    const all = selector => [...document.querySelectorAll(selector)];
    const shown = element => element.getClientRects().length > 0;
    const scroller = () => all('[data-timeline-root]').filter(shown)[0]?.closest('.messages-timeline-scroll');
    // Match the actual timeline ID, including the one assigned by a linked machine.
    const asked = id =>
        all('[data-message-role=user]').filter(shown).filter(e => e.dataset.messageId === id).pop();
    const past = (question, list) =>
        question.getBoundingClientRect().bottom - list.getBoundingClientRect().top - FADE;
    // A finished answer is read from its start, right below the question. The question can hold a
    // large picture. The list only keeps rows near the screen, so look for it from the end up.
    let active;
    const answer = async turn => {
        const list = scroller();
        for (let i = 0; list?.isConnected && i < 60; i++) {
            if (turn !== active) return false;
            const found = asked(turn.id);
            if (found) {
                list.scrollTop += past(found, list);
                return true;
            }
            if (list.scrollTop <= 0) break;
            list.scrollTop -= list.clientHeight * 0.8;
            await new Promise(requestAnimationFrame);
            await new Promise(requestAnimationFrame);
        }
        if (list && turn === active) list.scrollTop = list.scrollHeight;
        return false;
    };

    // While the client still lays out diagrams and pictures, it can go back to the end by itself.
    const HOLD_MS = 5000;
    let touched = false;
    const hold = turn => {
        const list = scroller();
        const until = performance.now() + HOLD_MS;
        touched = false;
        let moving = false;
        const back = () => {
            if (turn !== active || touched || performance.now() > until) list.removeEventListener('scroll', back);
            else if (!moving) {
                const question = asked(turn.id);
                if (question && Math.abs(past(question, list)) < 4) return;
                moving = true;
                answer(turn).finally(() => (moving = false));
            }
        };
        turn.release = () => list.removeEventListener('scroll', back);
        list.addEventListener('scroll', back);
    };

    // Android can't see how far the page has scrolled. A pull at its very top makes the card
    // smaller, so say at every touch whether it is there.
    document.addEventListener(
        'touchstart',
        event => {
            touched = true;
            let top = !all('[role=dialog], [role=menu]').some(shown);
            for (let e = event.target; top && e instanceof Element; e = e.parentElement)
                top = e.scrollTop <= 0;
            console.debug(top ? 'josReply:top' : 'josReply:scrolled');
        },
        {capture: true, passive: true},
    );

    window.josReply = {
        blocked,
        /**
         * Whether the page is connected, holds the conversation up to the question the card
         * follows, and has nothing that would write to it. A finished answer is shown from its
         * start, a running one at its end. After a restart of the server the page keeps the old
         * text without a word, and must not hide a newer answer.
         */
        ready: (paths, turns, finished, id) => {
            if (!active || active.turns !== turns || active.id !== id) {
                active?.release?.();
                active = {turns, id, ready: false, looking: false};
            }
            const turn = active;
            const list = scroller();
            if (
                !id || !list || !paths.includes(location.pathname) ||
                !style.isConnected ||
                socket?.readyState !== WebSocket.OPEN ||
                !all('[data-timeline-row-id]').some(shown) ||
                all(OWN + ', [contenteditable=true]').some(shown)
            )
                return false;
            if (turn.ready) return true;
            if (!finished) {
                if (!asked(id)) {
                    list.scrollTop = list.scrollHeight;
                    return false;
                }
                turn.ready = true;
                return true;
            }
            if (!turn.looking) {
                turn.looking = true;
                answer(turn)
                    .then(found => {
                        if (!found || turn !== active) return;
                        turn.ready = true;
                        hold(turn);
                    })
                    .finally(() => (turn.looking = false));
            }
            return false;
        },
        /** Closes an open picture, file or menu. Returns whether there was one. */
        back: () => {
            const open = all('[role=dialog], [role=menu]').filter(shown).pop();
            if (!open) return false;
            const focus = open.contains(document.activeElement) ? document.activeElement : open;
            focus.dispatchEvent(
                new KeyboardEvent('keydown', {
                    key: 'Escape',
                    code: 'Escape',
                    bubbles: true,
                    cancelable: true,
                }),
            );
            return true;
        },
    };
})();
