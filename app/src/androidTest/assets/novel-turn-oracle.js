function (vertical, reverse, useCurrentLayout = false) {
    const reader = window.novelReader, book = document.querySelector('.book-content'), root = book.firstElementChild;

    // Keep this independent of the production index: walk live rects in DOM order.
    function originalSearch() {
        const style = book.style;
        const left = parseFloat(style.paddingLeft), right = parseFloat(style.width) - parseFloat(style.paddingRight);
        const top = parseFloat(style.paddingTop), bottom = parseFloat(style.height) - parseFloat(style.paddingBottom);
        const visible = r => r.right > left && r.left < right && r.bottom > top && r.top < bottom;
        function path(element) {
            while (element !== root && /^(inline|ruby|contents)/.test(getComputedStyle(element).display)) {
                element = element.parentElement;
            }
            if (element === root) return '//body';
            if (element.id && !element.id.includes('"')) return 'id("' + element.id + '")';
            const parts = [];
            while (element !== root) {
                const siblings = Array.from(element.parentElement.children).filter(node => node.tagName === element.tagName);
                parts.unshift(element.tagName.toLowerCase() + '[' + (siblings.indexOf(element) + 1) + ']');
                element = element.parentElement;
            }
            return '//body/' + parts.join('/');
        }

        const walker = document.createTreeWalker(root, NodeFilter.SHOW_TEXT);
        let index = -1;
        while (walker.nextNode()) {
            const node = walker.currentNode;
            if (!node.textContent.trim() || node.parentElement.closest('style,script,rt,rp,.visually-hidden')) continue;
            index++;
            const range = document.createRange();
            range.selectNodeContents(node);
            if (!Array.from(range.getClientRects()).some(rect => rect.width > 0 && rect.height > 0 && visible(rect))) continue;
            let low = 0, high = node.length;
            while (low < high) {
                const middle = Math.floor((low + high) / 2);
                range.setStart(node, middle);
                range.setEnd(node, Math.min(node.length, middle + 1));
                const rect = range.getBoundingClientRect();
                if ((vertical ? rect.top : rect.left) < 0) low = middle + 1; else high = middle;
            }
            return { anchor: path(node.parentElement), location: JSON.stringify({ text: index, offset: low }) };
        }
        for (const image of root.querySelectorAll('img,svg')) {
            if (visible(image.getBoundingClientRect())) return { anchor: path(image.parentElement), location: null };
        }
        return { anchor: '//body', location: null };
    }

    const timings = [];
    let position = useCurrentLayout ? reader.state() : reader.layout(null);
    const count = position.count, viewport = innerWidth + 'x' + innerHeight;
    for (let i = 0, end = reverse ? 2 * count - 1 : count; i < end; i++) {
        const screen = i < count ? i : 2 * count - 2 - i;
        if (i > 0) {
            const start = performance.now();
            position = reader.turn(i < count ? 1 : -1);
            if (i < count) timings.push(performance.now() - start);
        }
        const expected = originalSearch();
        if (position.screen !== screen || position.vertical !== vertical ||
            position.anchor !== expected.anchor || position.location !== expected.location) {
            return { mismatch: { screen, actual: position, expected } };
        }
    }
    // Check activation separately so the measurement above uses the unmodified JS methods.
    let indexed = false;
    const delta = position.screen > 0 ? -1 : 1;
    const mapGet = Map.prototype.get;
    Map.prototype.get = function (key) {
        if (Number.isInteger(key) && new Error().stack.includes('indexedCandidates')) indexed = true;
        return mapGet.call(this, key);
    };
    try {
        reader.turn(delta);
    } finally {
        Map.prototype.get = mapGet;
    }
    if (count > 1) reader.turn(-delta);
    return { count, viewport, timings, indexed };
}
