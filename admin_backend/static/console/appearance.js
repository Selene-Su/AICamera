(() => {
  const root = document.documentElement;
  try {
    if (localStorage.getItem("aicamera-admin-theme") === "light") root.dataset.theme = "light";
  } catch (_) {}
  document.addEventListener("click", (event) => {
    if (!event.target.closest("[data-appearance]")) return;
    root.dataset.theme = root.dataset.theme === "light" ? "dark" : "light";
    try { localStorage.setItem("aicamera-admin-theme", root.dataset.theme); } catch (_) {}
  });
})();
