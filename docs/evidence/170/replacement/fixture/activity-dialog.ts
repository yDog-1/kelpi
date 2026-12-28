// Disposable test extension: expose one real, cancelable Pi UI prompt.
export default function (pi) {
  pi.registerCommand("inbox-confirm", { handler: async (_args, ctx) => {
    await ctx.ui.confirm("Synthetic Inbox confirmation", "Cancel to return to idle");
  } });
}
