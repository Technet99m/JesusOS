// The mobile shell has no system tray. Keep the primary window and backend
// alive until Quit, and handle local activation through Electron's singleton.
const { app } = require("electron");
let background = process.argv.includes("--jesus-background");
let quitting = false;
let primary;
let route;

function activate(args) {
  background = false;
  const target = args.find(arg => arg.startsWith("--jesus-thread="))?.split("=")[1];
  if (target && /^(linked\/)?[\w-]+\/(?:[\w-]+\/)?[\w:.-]+$/.test(target)) {
    route = target.split("/").map(encodeURIComponent).join("/");
  }
  if (!primary || primary.webContents.isLoadingMainFrame()) return;
  if (route && primary.webContents.getURL().startsWith("t3code://app/")) {
    void primary.loadURL("t3code://app/#/" + route);
    route = undefined;
  }
  primary.show();
  primary.focus();
}

app.on("before-quit", () => { quitting = true; });
app.on("second-instance", (_, args) => activate(args));
app.on("browser-window-created", (_, win) => {
  if (primary || win.getParentWindow()) return;
  primary = win;
  for (const method of ["show", "showInactive", "focus"]) {
    const original = win[method].bind(win);
    win[method] = () => { if (!background) original(); };
  }
  win.on("close", event => {
    if (!quitting) {
      event.preventDefault();
      win.hide();
    }
  });
  win.webContents.on("did-finish-load", () => {
    if (route) activate([]);
  });
});
if (!background) activate(process.argv);
