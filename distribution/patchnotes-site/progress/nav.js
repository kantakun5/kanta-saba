(function () {
  const toggle = document.getElementById("navToggle");
  const links = document.getElementById("siteLinks");
  const backdrop = document.getElementById("navBackdrop");
  if (!toggle || !links) return;

  const setOpen = (open) => {
    links.classList.toggle("open", open);
    document.body.classList.toggle("nav-open", open);
    toggle.setAttribute("aria-expanded", open ? "true" : "false");
    if (backdrop) {
      backdrop.hidden = !open;
      backdrop.setAttribute("aria-hidden", open ? "false" : "true");
    }
  };

  toggle.addEventListener("click", () => setOpen(!links.classList.contains("open")));
  backdrop?.addEventListener("click", () => setOpen(false));
  links.querySelectorAll("a").forEach((a) => a.addEventListener("click", () => setOpen(false)));
  document.addEventListener("keydown", (e) => {
    if (e.key === "Escape") setOpen(false);
  });
})();
