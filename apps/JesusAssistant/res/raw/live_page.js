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
    const send = WebSocket.prototype.send;
    WebSocket.prototype.send = function (data) {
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
        { display: none !important; }`;
    document.documentElement.append(style);

    const all = selector => [...document.querySelectorAll(selector)];
    const shown = element => element.getClientRects().length > 0;
    const scroller = () => all('[data-timeline-root]').filter(shown)[0]?.closest('.messages-timeline-scroll');
    // A finished answer is read from its question. The list only keeps rows near the screen.
    const question = async () => {
        for (let i = 0, list; i < 60 && (list = scroller()); i++) {
            const asked = all('[data-message-role=user]').filter(shown).pop();
            if (asked) {
                list.scrollTop +=
                    asked.getBoundingClientRect().top - list.getBoundingClientRect().top - 8;
                return;
            }
            if (list.scrollTop <= 0) return;
            list.scrollTop -= list.clientHeight * 0.8;
            await new Promise(requestAnimationFrame);
            await new Promise(requestAnimationFrame);
        }
    };

    // Android can't see how far the page has scrolled. A pull at its very top makes the card
    // smaller, so say at every touch whether it is there.
    document.addEventListener(
        'touchstart',
        event => {
            let top = !all('[role=dialog], [role=menu]').some(shown);
            for (let e = event.target; top && e instanceof Element; e = e.parentElement)
                top = e.scrollTop <= 0;
            console.debug(top ? 'josReply:top' : 'josReply:scrolled');
        },
        {capture: true, passive: true},
    );

    let turns = -1, placed = false;
    window.josReply = {
        blocked,
        /**
         * Whether the conversation is there, without anything that would write to it, and at the
         * right place. A running answer stays at its end, as the client opens it.
         */
        ready: (paths, count, finished) => {
            if (
                !paths.includes(location.pathname) ||
                !style.isConnected ||
                !all('[data-timeline-row-id]').some(shown) ||
                all(OWN + ', [contenteditable=true]').some(shown)
            )
                return false;
            if (turns !== count) {
                turns = count;
                placed = !finished;
                if (finished) setTimeout(() => question().finally(() => (placed = true)), 100);
            }
            return placed;
        },
        /** Follows a question that was just sent. */
        end: () => {
            const list = scroller();
            if (list) list.scrollTop = list.scrollHeight;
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
