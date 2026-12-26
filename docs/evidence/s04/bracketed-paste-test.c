#include <assert.h>
#include <string.h>
#include "vterm.h"

static void feed(VTerm *vt, const char *s) {
    assert(vterm_input_write(vt, s, strlen(s)) == strlen(s));
}

int main(void) {
    VTerm *vt = vterm_new(24, 80);
    VTermState *state = vterm_obtain_state(vt);
    vterm_state_reset(state, 1);
    assert(!vterm_state_get_bracketed_paste(state));
    feed(vt, "\033[?20");
    assert(!vterm_state_get_bracketed_paste(state));
    feed(vt, "04h");
    assert(vterm_state_get_bracketed_paste(state));
    vterm_set_size(vt, 30, 100);
    assert(vterm_state_get_bracketed_paste(state));
    feed(vt, "\033[?");
    assert(vterm_state_get_bracketed_paste(state));
    feed(vt, "2004l");
    assert(!vterm_state_get_bracketed_paste(state));
    feed(vt, "\033[?2004h");
    vterm_state_reset(state, 1);
    assert(!vterm_state_get_bracketed_paste(state));
    vterm_free(vt);
    return 0;
}
