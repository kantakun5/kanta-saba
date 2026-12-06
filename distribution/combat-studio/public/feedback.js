import {
  BONE_NAMES,
  BONE_SPACES,
  CAMERA_MODES,
  EASINGS,
  PARTICLE_KINDS,
  ANCHORS,
  TRAIL_STYLES,
  WEAPONS,
  clamp,
  evaluatePose,
} from "/motion-eval.js";

function roundTo(val, digits) {
  const p = Math.pow(10, digits);
  return Math.round((Number(val) || 0) * p) / p;
}

function makeCopyId(baseId, list) {
  const used = new Set((list || []).map((x) => x.id));
  const stem = String(baseId || "item").replace(/_copy\d*$/, "");
  let n = 1;
  let cand = `${stem}_copy`;
  while (used.has(cand)) {
    n += 1;
    cand = `${stem}_copy${n}`;
  }
  return cand;
}

function resolveCanonicalWeapon(w) {
  const up = String(w || "SWORD").toUpperCase();
  if (up === "DIAMOND_SWORD") return "SWORD";
  if (up === "NETHERITE_AXE") return "AXE";
  if (up === "BLAZE_ROD") return "STAFF";
  if (up === "NETHERITE_HOE") return "SCYTHE";
  return WEAPONS.includes(up) ? up : "SWORD";
}

export class SidePanelController {
  constructor(dom, callbacks) {
    this.dom = dom;
    this.cb = callbacks;
    this.motion = null;
    this.selected = null;
    this.currentFrame = 0;
    this.entriesByMotion = new Map();

    this._bindTabs();
    this._bindFeedbackActions();
  }

  _bindTabs() {
    const switchTab = (tab) => {
      const isInsp = tab === "inspector";
      this.dom.tabInspectorBtn.classList.toggle("active", isInsp);
      this.dom.tabFeedbackBtn.classList.toggle("active", !isInsp);
      this.dom.tabInspectorBtn.setAttribute("aria-selected", String(isInsp));
      this.dom.tabFeedbackBtn.setAttribute("aria-selected", String(!isInsp));
      this.dom.tabInspector.classList.toggle("hidden", !isInsp);
      this.dom.tabFeedback.classList.toggle("hidden", isInsp);
    };
    this.dom.tabInspectorBtn.addEventListener("click", () => switchTab("inspector"));
    this.dom.tabFeedbackBtn.addEventListener("click", () => switchTab("feedback"));
    this.switchTab = switchTab;
  }

  _bindFeedbackActions() {
    const addNote = () => {
      if (!this.motion) return;
      const raw = this.dom.feedbackNoteInput.value.trim();
      if (!raw) return;
      const prefix = this.getTargetPrefix();
      const formatted = `${prefix} ${raw}`;
      const list = this._getEntries(this.motion.id);
      list.push({
        id: `fb_${Date.now()}_${Math.random().toString(36).slice(2, 6)}`,
        frame: this._getJumpFrame(),
        formatted,
      });
      this.dom.feedbackNoteInput.value = "";
      this.renderFeedbackList();
      this.cb.onStatus("レビュー指摘を追加しました", "ok");
    };

    this.dom.btnAddFeedback.addEventListener("click", addNote);
    this.dom.feedbackNoteInput.addEventListener("keydown", (e) => {
      if (e.key === "Enter") {
        e.preventDefault();
        addNote();
      }
    });

    this.dom.btnCopyFeedback.addEventListener("click", async () => {
      const text = this.dom.feedbackPreview.value;
      if (!text) {
        this.cb.onStatus("コピーする指摘がありません", "err");
        return;
      }
      try {
        if (navigator.clipboard && navigator.clipboard.writeText) {
          await navigator.clipboard.writeText(text);
        } else {
          this.dom.feedbackPreview.select();
          document.execCommand("copy");
        }
        this.cb.onStatus("指摘を1クリックコピーしました", "ok");
      } catch {
        this.dom.feedbackPreview.select();
        document.execCommand("copy");
        this.cb.onStatus("指摘をコピーしました", "ok");
      }
    });
  }

  _getEntries(motionId) {
    if (!this.entriesByMotion.has(motionId)) {
      this.entriesByMotion.set(motionId, []);
    }
    return this.entriesByMotion.get(motionId);
  }

  _getJumpFrame() {
    if (!this.selected || !this.motion) return this.currentFrame;
    if (this.selected.track === "sounds") {
      const it = this.motion.sounds?.[this.selected.index];
      return it ? Number(it.frame) : this.currentFrame;
    }
    if (this.selected.track === "bones") {
      return Number(this.selected.frame) ?? this.currentFrame;
    }
    const item = this.motion[this.selected.track]?.[this.selected.index];
    return item ? Number(item.startFrame) : this.currentFrame;
  }

  getTargetPrefix() {
    if (!this.motion || !this.selected) {
      return `[${Math.round(this.currentFrame)}F][frame]`;
    }
    const tr = this.selected.track;
    if (tr === "bones") {
      return `[${Math.round(this.selected.frame)}F][bones: ${this.selected.bone}]`;
    }
    if (tr === "sounds") {
      const item = this.motion.sounds?.[this.selected.index];
      const f = item ? Number(item.frame) : this.selected.frame;
      const id = item?.id || this.selected.id;
      return `[${Math.round(f)}F][sounds: ${id}]`;
    }
    const item = this.motion[tr]?.[this.selected.index];
    if (item) {
      return `[${item.startFrame}F〜${item.endFrame}F][${tr}: ${item.id}]`;
    }
    return `[${Math.round(this.currentFrame)}F][frame]`;
  }

  setContext(motion, frame, selected) {
    this.motion = motion;
    this.currentFrame = frame;
    this.selected = selected;
    this.dom.feedbackTargetBadge.textContent = this.getTargetPrefix();
    this.renderInspector();
    this.renderFeedbackList();
  }

  updateFrame(frame) {
    this.currentFrame = frame;
    this.dom.feedbackTargetBadge.textContent = this.getTargetPrefix();
  }

  renderFeedbackList() {
    if (!this.motion) return;
    const list = this._getEntries(this.motion.id);
    this.dom.feedbackCountBadge.textContent = String(list.length);
    this.dom.feedbackList.innerHTML = "";
    for (const entry of list) {
      const li = document.createElement("li");
      li.className = "feedback-item";

      const span = document.createElement("span");
      span.className = "feedback-item-text";
      span.textContent = entry.formatted;
      span.title = "クリックでこのフレームへ移動";
      span.addEventListener("click", () => this.cb.onJumpFrame(entry.frame));

      const del = document.createElement("button");
      del.type = "button";
      del.className = "feedback-del-btn";
      del.textContent = "×";
      del.title = "削除";
      del.addEventListener("click", () => {
        const idx = list.findIndex((x) => x.id === entry.id);
        if (idx !== -1) list.splice(idx, 1);
        this.renderFeedbackList();
      });

      li.append(span, del);
      this.dom.feedbackList.appendChild(li);
    }

    const header = list.length > 0 ? `# ${this.motion.id} (${this.motion.name})\n` : "";
    this.dom.feedbackPreview.value = header + list.map((e) => e.formatted).join("\n");
  }

  _beforeMutate(coalesceKey = null) {
    if (this.cb.onBeforeMutate) this.cb.onBeforeMutate(coalesceKey);
  }

  _renderClipSettings(content) {
    const m = this.motion;
    const header = document.createElement("div");
    header.className = "insp-header";
    const kindSpan = document.createElement("span");
    kindSpan.className = "insp-kind";
    kindSpan.textContent = "CLIP SETTINGS";
    const idSpan = document.createElement("span");
    idSpan.className = "label-muted";
    idSpan.textContent = m.id || "";
    header.append(kindSpan, idSpan);
    content.appendChild(header);

    const card = document.createElement("div");
    card.className = "clip-settings-card";
    const grid = document.createElement("div");
    grid.className = "insp-grid";
    card.appendChild(grid);

    const addRow = (label, el) => {
      const lbl = document.createElement("label");
      lbl.className = "insp-label";
      lbl.textContent = label;
      grid.append(lbl, el);
    };

    const nameInp = document.createElement("input");
    nameInp.id = "clipNameInput";
    nameInp.type = "text";
    nameInp.className = "insp-input";
    nameInp.value = String(m.name || "");
    nameInp.addEventListener("input", () => {
      this._beforeMutate("clip-name");
      m.name = nameInp.value;
      this.cb.onMotionEdited({ rebuildClipMeta: true });
    });
    addRow("name", nameInp);

    const totalInp = document.createElement("input");
    totalInp.id = "clipTotalFramesInput";
    totalInp.type = "number";
    totalInp.min = "1";
    totalInp.max = "240";
    totalInp.step = "1";
    totalInp.className = "insp-input";
    totalInp.value = String(m.totalFrames || 60);
    totalInp.addEventListener("change", () => {
      const rawTotal = Number(totalInp.value);
      const v = clamp(Math.round(totalInp.value.trim() !== "" && Number.isFinite(rawTotal) ? rawTotal : 60), 1, 240);
      totalInp.value = String(v);
      if (v !== m.totalFrames) {
        this._beforeMutate("clip-totalFrames");
        m.totalFrames = v;
        this.cb.onMotionEdited({ rebuildTimeline: true });
      }
    });
    addRow("totalFrames", totalInp);

    const weaponSel = document.createElement("select");
    weaponSel.id = "clipWeaponSelect";
    weaponSel.className = "insp-input";
    const curWeapon = resolveCanonicalWeapon(m.weapon);
    for (const w of WEAPONS) {
      const opt = document.createElement("option");
      opt.value = w;
      opt.textContent = w;
      if (w === curWeapon) opt.selected = true;
      weaponSel.appendChild(opt);
    }
    weaponSel.addEventListener("change", () => {
      this._beforeMutate("clip-weapon");
      m.weapon = weaponSel.value;
      this.cb.onMotionEdited({ rebuildClipMeta: true });
    });
    addRow("weapon", weaponSel);

    const kfInp = document.createElement("input");
    kfInp.id = "clipKeyFramesInput";
    kfInp.type = "text";
    kfInp.className = "insp-input";
    kfInp.placeholder = "例: 0, 12, 24";
    kfInp.value = Array.isArray(m.keyFrames) ? m.keyFrames.join(", ") : "";
    kfInp.addEventListener("change", () => {
      this._beforeMutate("clip-keyframes");
      const nums = kfInp.value
        .split(/[,\s]+/)
        .map((s) => s.trim())
        .filter((s) => s.length > 0 && Number.isFinite(Number(s)))
        .map((s) => clamp(Math.round(Number(s)), 0, m.totalFrames));
      m.keyFrames = Array.from(new Set(nums)).sort((a, b) => a - b);
      kfInp.value = m.keyFrames.join(", ");
      this.cb.onMotionEdited();
    });
    addRow("keyFrames", kfInp);

    const qaTitle = document.createElement("div");
    qaTitle.className = "label-muted";
    qaTitle.textContent = "クイック加工ツール";
    card.appendChild(qaTitle);

    const qaGrid = document.createElement("div");
    qaGrid.className = "quick-actions";

    const makeQuickBtn = (id, label, handler) => {
      const b = document.createElement("button");
      b.id = id;
      b.type = "button";
      b.className = "btn btn-sm";
      b.textContent = label;
      b.addEventListener("click", handler);
      qaGrid.appendChild(b);
      return b;
    };

    const scaleMotion = (factor, label) => {
      this._beforeMutate(null);
      for (const bone of BONE_NAMES) {
        const maxRot = bone === "root" ? 720 : 360;
        const maxPos = bone === "root" ? 3.2 : 1.5;
        for (const kf of m.bones?.[bone] || []) {
          if (Array.isArray(kf.rot)) {
            kf.rot = kf.rot.map((v) => clamp(roundTo((Number(v) || 0) * factor, 1), -maxRot, maxRot));
          }
          if (Array.isArray(kf.pos)) {
            const posCap = (kf.space === "root") ? 3.2 : maxPos;
            kf.pos = kf.pos.map((v) => clamp(roundTo((Number(v) || 0) * factor, 3), -posCap, posCap));
          }
        }
      }
      this.cb.onMotionEdited();
      this.cb.onStatus(`モーション${label}を適用`, "ok");
    };

    makeQuickBtn("btnBoostMotion", "強度 +10%", () => scaleMotion(1.1, "強度 +10%"));
    makeQuickBtn("btnSoftenMotion", "強度 -10%", () => scaleMotion(0.9, "強度 -10%"));

    makeQuickBtn("btnMirrorMotion", "左右ミラー", () => {
      this._beforeMutate(null);
      const bones = m.bones || {};
      const swapBones = (a, b) => {
        const tmp = bones[a];
        bones[a] = bones[b] || [];
        bones[b] = tmp || [];
      };
      swapBones("leftArm", "rightArm");
      swapBones("leftForearm", "rightForearm");
      swapBones("leftLeg", "rightLeg");
      swapBones("leftShin", "rightShin");
      if ((bones.leftWeapon && bones.leftWeapon.length > 0)) {
        swapBones("leftWeapon", "weapon");
      }
      for (const bone of BONE_NAMES) {
        for (const kf of bones[bone] || []) {
          if (Array.isArray(kf.pos)) {
            kf.pos[0] = roundTo(-(Number(kf.pos[0]) || 0), 3);
          }
          if (Array.isArray(kf.rot)) {
            kf.rot[1] = roundTo(-(Number(kf.rot[1]) || 0), 1);
            kf.rot[2] = roundTo(-(Number(kf.rot[2]) || 0), 1);
          }
        }
      }
      for (const listKey of ["particles", "hitboxes", "camera"]) {
        for (const ev of m[listKey] || []) {
          if (Array.isArray(ev.offset)) ev.offset[0] = roundTo(-(Number(ev.offset[0]) || 0), 3);
          if (listKey === "camera") {
            if (Number.isFinite(Number(ev.yawDelta))) {
              ev.yawDelta = roundTo(-Number(ev.yawDelta), 1);
            }
            if (Number.isFinite(Number(ev.rollDelta))) {
              ev.rollDelta = roundTo(-Number(ev.rollDelta), 1);
            }
          }
        }
      }
      for (const tr of m.trails || []) {
        if (tr.tiltDeg !== undefined && tr.tiltDeg !== null && tr.tiltDeg !== "" && Number.isFinite(Number(tr.tiltDeg))) {
          tr.tiltDeg = roundTo(-Number(tr.tiltDeg), 1);
        }
      }
      this.cb.onMotionEdited();
      this.cb.onStatus("左右ミラーを適用しました", "ok");
    });

    makeQuickBtn("btnAddAllBoneKeys", "現在Fに全ボーンキー追加", () => {
      this._beforeMutate(null);
      const f = clamp(Math.round(this.currentFrame), 0, m.totalFrames);
      const pose = evaluatePose(m, f);
      if (!m.bones) m.bones = {};
      for (const bone of BONE_NAMES) {
        if (!Array.isArray(m.bones[bone])) m.bones[bone] = [];
        const p = pose[bone] || { pos: [0, 0, 0], rot: [0, 0, 0], scale: [1, 1, 1], space: "hand" };
        const nextPos = p.pos.map((v) => roundTo(v, 3));
        const nextRot = p.rot.map((v) => roundTo(v, 1));
        const hasCustomScale = Array.isArray(p.scale) && p.scale.some((v) => Math.abs((Number(v) || 1) - 1) > 1e-3);
        const isRootSpace = p.space === "root";
        const existing = m.bones[bone].find((k) => Number(k.frame) === f);
        if (existing) {
          existing.pos = nextPos;
          existing.rot = nextRot;
          if (hasCustomScale) existing.scale = p.scale.map((v) => roundTo(v, 2));
          if (isRootSpace) existing.space = "root";
        } else {
          const newKf = { frame: f, pos: nextPos, rot: nextRot, ease: "easeInOutCubic" };
          if (hasCustomScale) newKf.scale = p.scale.map((v) => roundTo(v, 2));
          if (isRootSpace) newKf.space = "root";
          m.bones[bone].push(newKf);
          m.bones[bone].sort((a, b) => Number(a.frame) - Number(b.frame));
        }
      }
      this.cb.onMotionEdited();
      this.cb.onStatus(`${f}F に全${BONE_NAMES.length}ボーンのキーを追加しました`, "ok");
    });

    card.appendChild(qaGrid);
    content.appendChild(card);
  }

  _duplicateSelected() {
    const m = this.motion;
    const sel = this.selected;
    if (!m || !sel) return;
    const tr = sel.track;
    const total = Math.max(1, m.totalFrames);

    if (tr === "bones") {
      const list = m.bones?.[sel.bone] || [];
      const kf = list.find((k) => Number(k.frame) === Number(sel.frame));
      if (!kf) return;
      this._beforeMutate(null);
      const used = new Set(list.map((k) => Number(k.frame)));
      let targetF = clamp(Number(kf.frame) + 2, 0, total);
      if (used.has(targetF)) { targetF = clamp(Number(kf.frame) + 1, 0, total); }
      if (used.has(targetF)) {
        for (let f = 0; f <= total; f += 1) {
          if (!used.has(f)) { targetF = f; break; }
        }
      }
      const clone = {
        frame: targetF,
        pos: [...(kf.pos || [0, 0, 0])],
        rot: [...(kf.rot || [0, 0, 0])],
        ease: kf.ease || "linear",
      };
      if (Array.isArray(kf.scale)) clone.scale = [...kf.scale];
      if (kf.space) clone.space = kf.space;
      list.push(clone);
      list.sort((a, b) => Number(a.frame) - Number(b.frame));
      const idx = list.indexOf(clone);
      this.cb.onMotionEdited();
      this.cb.onSelectEvent({ track: "bones", id: sel.bone, bone: sel.bone, index: idx, frame: targetF });
      this.cb.onStatus(`${sel.bone} キーを ${targetF}F へ複製しました`, "ok");
      return;
    }

    if (tr === "sounds") {
      const list = m.sounds || [];
      const item = list[sel.index];
      if (!item) return;
      this._beforeMutate(null);
      const copy = structuredClone(item);
      copy.id = makeCopyId(item.id, list);
      copy.frame = clamp(Math.round((Number(item.frame) || 0) + 2), 0, total);
      list.push(copy);
      list.sort((a, b) => Number(a.frame) - Number(b.frame));
      const idx = list.indexOf(copy);
      this.cb.onMotionEdited();
      this.cb.onSelectEvent({ track: "sounds", id: copy.id, index: idx, frame: copy.frame });
      this.cb.onStatus(`SE ${copy.id} を複製しました`, "ok");
      return;
    }

    const list = m[tr] || [];
    const item = list[sel.index];
    if (!item) return;
    this._beforeMutate(null);
    const copy = structuredClone(item);
    copy.id = makeCopyId(item.id, list);
    const dur = Math.max(0, (Number(item.endFrame) || 0) - (Number(item.startFrame) || 0));
    const sf = clamp(Math.round((Number(item.startFrame) || 0) + 2), 0, Math.max(0, total - dur));
    copy.startFrame = sf;
    copy.endFrame = clamp(sf + dur, sf, total);
    list.push(copy);
    const idx = list.length - 1;
    this.cb.onMotionEdited();
    this.cb.onSelectEvent({
      track: tr,
      id: copy.id,
      index: idx,
      startFrame: copy.startFrame,
      endFrame: copy.endFrame,
    });
    this.cb.onStatus(`${tr}: ${copy.id} を複製しました`, "ok");
  }

  _deleteSelected() {
    const m = this.motion;
    const sel = this.selected;
    if (!m || !sel) return;
    const tr = sel.track;

    if (tr === "bones") {
      const list = m.bones?.[sel.bone];
      const idx = Array.isArray(list) ? list.findIndex((k) => Number(k.frame) === Number(sel.frame)) : -1;
      if (idx === -1) return;
      this._beforeMutate(null);
      list.splice(idx, 1);
      this.cb.onSelectEvent(null);
      this.cb.onMotionEdited();
      this.cb.onStatus(`${sel.bone} (${sel.frame}F) を削除しました`, "ok");
      return;
    }

    const list = m[tr];
    if (!Array.isArray(list) || sel.index < 0 || sel.index >= list.length) return;
    this._beforeMutate(null);
    list.splice(sel.index, 1);
    this.cb.onSelectEvent(null);
    this.cb.onMotionEdited();
    this.cb.onStatus(`${tr}: ${sel.id || ""} を削除しました`, "ok");
  }

  _moveSelectedToCurrentFrame() {
    const m = this.motion;
    const sel = this.selected;
    if (!m || !sel) return;
    const tr = sel.track;
    const total = Math.max(1, m.totalFrames);
    const f = clamp(Math.round(this.currentFrame), 0, total);

    if (tr === "bones") {
      const list = m.bones?.[sel.bone] || [];
      const kf = list.find((k) => Number(k.frame) === Number(sel.frame));
      if (!kf) return;
      this._beforeMutate(null);
      kf.frame = f;
      list.sort((a, b) => Number(a.frame) - Number(b.frame));
      const idx = list.indexOf(kf);
      this.cb.onMotionEdited();
      this.cb.onSelectEvent({ track: "bones", id: sel.bone, bone: sel.bone, index: idx, frame: f });
      return;
    }

    if (tr === "sounds") {
      const list = m.sounds || [];
      const item = list[sel.index];
      if (!item) return;
      this._beforeMutate(null);
      item.frame = f;
      list.sort((a, b) => Number(a.frame) - Number(b.frame));
      const idx = list.indexOf(item);
      this.cb.onMotionEdited();
      this.cb.onSelectEvent({ track: "sounds", id: item.id, index: idx, frame: f });
      return;
    }

    const list = m[tr] || [];
    const item = list[sel.index];
    if (!item) return;
    this._beforeMutate(null);
    const dur = Math.max(0, (Number(item.endFrame) || 0) - (Number(item.startFrame) || 0));
    const sf = clamp(f, 0, Math.max(0, total - dur));
    const ef = clamp(sf + dur, sf, total);
    item.startFrame = sf;
    item.endFrame = ef;
    this.cb.onMotionEdited();
    this.cb.onSelectEvent({ track: tr, id: item.id, index: sel.index, startFrame: sf, endFrame: ef });
  }

  renderInspector() {
    const empty = this.dom.inspectorEmpty;
    const content = this.dom.inspectorContent;
    if (!this.motion) {
      empty.classList.remove("hidden");
      content.classList.add("hidden");
      content.innerHTML = "";
      return;
    }

    if (!this.selected) {
      empty.classList.remove("hidden");
      content.classList.remove("hidden");
      content.innerHTML = "";
      this._renderClipSettings(content);
      return;
    }

    empty.classList.add("hidden");
    content.classList.remove("hidden");
    content.innerHTML = "";

    const tr = this.selected.track;
    const header = document.createElement("div");
    header.className = "insp-header";
    const kindSpan = document.createElement("span");
    kindSpan.className = "insp-kind";
    kindSpan.textContent = tr.toUpperCase();
    const idSpan = document.createElement("span");
    idSpan.className = "label-muted";
    idSpan.textContent = this.selected.id || "";
    header.append(kindSpan, idSpan);
    content.appendChild(header);

    const hasTarget = tr === "bones"
      ? Boolean((this.motion.bones?.[this.selected.bone] || []).find((k) => Number(k.frame) === Number(this.selected.frame)))
      : tr === "sounds"
        ? Boolean(this.motion.sounds?.[this.selected.index])
        : Boolean(this.motion[tr]?.[this.selected.index]);

    const actionRow = document.createElement("div");
    actionRow.className = "insp-actions";
    const mkAction = (id, text, cls, handler) => {
      const btn = document.createElement("button");
      btn.id = id;
      btn.type = "button";
      btn.className = `btn btn-sm ${cls}`;
      btn.textContent = text;
      btn.disabled = !hasTarget;
      btn.addEventListener("click", handler);
      actionRow.appendChild(btn);
      return btn;
    };
    mkAction("btnDuplicateEvent", "複製", "", () => this._duplicateSelected());
    mkAction("btnDeleteEvent", "削除", "btn-danger", () => this._deleteSelected());
    mkAction("btnMoveToCurrentFrame", "現在Fへ移動", "", () => this._moveSelectedToCurrentFrame());
    content.appendChild(actionRow);

    const grid = document.createElement("div");
    grid.className = "insp-grid";
    content.appendChild(grid);

    const addField = (label, el) => {
      const lbl = document.createElement("label");
      lbl.className = "insp-label";
      lbl.textContent = label;
      grid.append(lbl, el);
    };

    const addNum = (label, obj, key, step = 1, min = -9999, max = 9999, onValChange = null, defaultVal = 0) => {
      const input = document.createElement("input");
      input.type = "number";
      input.step = String(step);
      input.min = String(min);
      input.max = String(max);
      input.className = "insp-input";
      input.dataset.field = key;
      input.value = String(obj[key] ?? defaultVal);
      const applyNum = (syncInput) => {
        if (input.value.trim() === "") return;
        const raw = Number(input.value);
        if (!Number.isFinite(raw)) return;
        const rounded = step === 1 ? Math.round(raw) : raw;
        const clamped = clamp(rounded, min, max);
        this._beforeMutate(`num:${tr}:${key}`);
        obj[key] = clamped;
        if (syncInput || raw > max || (min <= 0 && raw < min)) {
          input.value = String(clamped);
        }
        this.dom.feedbackTargetBadge.textContent = this.getTargetPrefix();
        if (onValChange) onValChange(obj[key]);
        this.cb.onMotionEdited();
      };
      input.addEventListener("input", () => applyNum(false));
      input.addEventListener("change", () => applyNum(true));
      addField(label, input);
      return input;
    };

    const addOptionalNum = (label, obj, key, step = 1, min = -90, max = 90, placeholder = "自動") => {
      const input = document.createElement("input");
      input.type = "number";
      input.step = String(step);
      input.min = String(min);
      input.max = String(max);
      input.placeholder = placeholder;
      input.className = "insp-input";
      input.value = (obj[key] !== undefined && obj[key] !== null && Number.isFinite(Number(obj[key]))) ? String(obj[key]) : "";
      input.addEventListener("input", () => {
        this._beforeMutate(`optnum:${tr}:${key}`);
        if (input.value.trim() === "") {
          delete obj[key];
        } else {
          const v = Number(input.value);
          if (Number.isFinite(v)) obj[key] = clamp(v, min, max);
        }
        this.cb.onMotionEdited();
      });
      addField(label, input);
    };

    const addText = (label, obj, key) => {
      const input = document.createElement("input");
      input.type = "text";
      input.className = "insp-input";
      input.value = String(obj[key] ?? "");
      input.addEventListener("input", () => {
        this._beforeMutate(`text:${tr}:${key}`);
        obj[key] = input.value;
        if (key === "id") this.selected.id = input.value;
        this.dom.feedbackTargetBadge.textContent = this.getTargetPrefix();
        this.cb.onMotionEdited();
      });
      addField(label, input);
    };

    const addColor = (label, obj, key) => {
      const input = document.createElement("input");
      input.type = "color";
      input.className = "insp-input";
      input.style.height = "26px";
      input.value = /^#[0-9a-fA-F]{6}$/.test(obj[key] || "") ? obj[key] : "#38bdf8";
      input.addEventListener("input", () => {
        this._beforeMutate(`color:${tr}:${key}`);
        obj[key] = input.value;
        this.cb.onMotionEdited();
      });
      addField(label, input);
    };

    const addSelect = (label, obj, key, options, fallback = null) => {
      const sel = document.createElement("select");
      sel.className = "insp-input";
      const cur = obj[key] ?? fallback;
      for (const opt of options) {
        const o = document.createElement("option");
        o.value = opt;
        o.textContent = opt;
        if (cur === opt) o.selected = true;
        sel.appendChild(o);
      }
      sel.addEventListener("change", () => {
        this._beforeMutate(`select:${tr}:${key}`);
        obj[key] = sel.value;
        this.cb.onMotionEdited();
      });
      addField(label, sel);
    };

    const addVec3 = (label, obj, key, step = 0.05) => {
      const wrap = document.createElement("div");
      wrap.className = "vec-row";
      if (!Array.isArray(obj[key])) obj[key] = [0, 0, 0];
      for (let i = 0; i < 3; i += 1) {
        const inp = document.createElement("input");
        inp.type = "number";
        inp.step = String(step);
        inp.className = "insp-input";
        inp.value = String(obj[key][i] ?? 0);
        inp.addEventListener("input", () => {
          const v = Number(inp.value);
          if (Number.isFinite(v)) {
            this._beforeMutate(`vec:${tr}:${key}:${i}`);
            obj[key][i] = v;
            this.cb.onMotionEdited();
          }
        });
        wrap.appendChild(inp);
      }
      addField(label, wrap);
    };

    const addVec3Sliders = (label, obj, key, axes, min, max, step, defaultVec = [0, 0, 0], lazyInit = false) => {
      const box = document.createElement("div");
      box.className = "vec-sliders";
      if (!lazyInit && !Array.isArray(obj[key])) obj[key] = [...defaultVec];
      const curVec = Array.isArray(obj[key]) ? obj[key] : defaultVec;
      const inputs = [];
      for (let i = 0; i < 3; i += 1) {
        const row = document.createElement("div");
        row.className = "vec-axis-row";
        const tag = document.createElement("span");
        tag.className = "vec-axis-tag";
        tag.textContent = axes[i];

        const initVal = Number.isFinite(Number(curVec[i])) ? Number(curVec[i]) : defaultVec[i];
        const range = document.createElement("input");
        range.type = "range";
        range.className = "insp-range";
        range.dataset.field = `${key}_${i}`;
        range.min = String(min);
        range.max = String(max);
        range.step = String(step);
        range.value = String(clamp(initVal, min, max));

        const num = document.createElement("input");
        num.type = "number";
        num.className = "insp-input";
        num.dataset.field = `${key}_${i}`;
        num.min = String(min);
        num.max = String(max);
        num.step = String(step);
        num.value = String(initVal);

        const syncVal = (raw) => {
          const v = Number(raw);
          if (!Number.isFinite(v)) return;
          this._beforeMutate(`bone:${key}:${i}`);
          if (!Array.isArray(obj[key])) obj[key] = [...defaultVec];
          const val = clamp(step >= 1 ? Math.round(v) : roundTo(v, 3), min, max);
          obj[key][i] = val;
          range.value = String(val);
          num.value = String(val);
          this.cb.onMotionEdited();
        };
        range.addEventListener("input", () => syncVal(range.value));
        num.addEventListener("input", () => syncVal(num.value));

        row.append(tag, range, num);
        box.appendChild(row);
        inputs.push({ range, num });
      }
      addField(label, box);
      return inputs;
    };

    if (tr === "bones") {
      const boneSel = document.createElement("select");
      boneSel.className = "insp-input";
      for (const b of BONE_NAMES) {
        const o = document.createElement("option");
        o.value = b;
        o.textContent = b;
        if (b === this.selected.bone) o.selected = true;
        boneSel.appendChild(o);
      }
      boneSel.addEventListener("change", () => {
        if (this.cb.onSelectBone) {
          this.cb.onSelectBone(boneSel.value, this.selected.frame);
        } else {
          this.selected.bone = boneSel.value;
          this.selected.id = boneSel.value;
          this.dom.feedbackTargetBadge.textContent = this.getTargetPrefix();
          this.renderInspector();
        }
      });
      addField("ボーン", boneSel);

      const boneList = this.motion.bones?.[this.selected.bone] || [];
      const kf = boneList.find((k) => Number(k.frame) === Number(this.selected.frame));
      if (!kf) {
        const msg = document.createElement("div");
        msg.className = "label-muted";
        msg.textContent = `${this.selected.frame}F には ${this.selected.bone} のキーがありません`;
        content.appendChild(msg);

        const insertBtn = document.createElement("button");
        insertBtn.id = "btnInsertBoneKey";
        insertBtn.type = "button";
        insertBtn.className = "btn btn-primary btn-sm";
        insertBtn.textContent = "現在Fにポーズをキー化";
        insertBtn.addEventListener("click", () => {
          this._beforeMutate(null);
          const targetF = clamp(Math.round(this.selected.frame ?? this.currentFrame), 0, this.motion.totalFrames);
          const pose = evaluatePose(this.motion, targetF)[this.selected.bone] || { pos: [0, 0, 0], rot: [0, 0, 0], scale: [1, 1, 1], space: "hand" };
          if (!this.motion.bones) this.motion.bones = {};
          if (!Array.isArray(this.motion.bones[this.selected.bone])) this.motion.bones[this.selected.bone] = [];
          const arr = this.motion.bones[this.selected.bone];
          const newKf = {
            frame: targetF,
            pos: pose.pos.map((v) => roundTo(v, 3)),
            rot: pose.rot.map((v) => roundTo(v, 1)),
            ease: "easeInOutCubic",
          };
          if (Array.isArray(pose.scale) && pose.scale.some((v) => Math.abs((Number(v) || 1) - 1) > 1e-3)) {
            newKf.scale = pose.scale.map((v) => roundTo(v, 2));
          }
          if (pose.space === "root") newKf.space = "root";
          arr.push(newKf);
          arr.sort((a, b) => Number(a.frame) - Number(b.frame));
          this.selected.index = arr.indexOf(newKf);
          this.selected.frame = targetF;
          this.cb.onMotionEdited();
          this.renderInspector();
        });
        content.appendChild(insertBtn);
        return;
      }

      addNum("frame", kf, "frame", 1, 0, this.motion.totalFrames, (newF) => {
        this.selected.frame = newF;
        boneList.sort((a, b) => Number(a.frame) - Number(b.frame));
        this.selected.index = boneList.indexOf(kf);
      });
      const isRootOrDetached = this.selected.bone === "root" || kf.space === "root";
      const posRange = isRootOrDetached ? 3.2 : 1.5;
      const rotRange = this.selected.bone === "root" ? 720 : 360;
      const posCtrls = addVec3Sliders("pos [x,y,z]", kf, "pos", ["X", "Y", "Z"], -posRange, posRange, 0.02, [0, 0, 0], false);
      const rotCtrls = addVec3Sliders("rot [rx,ry,rz]", kf, "rot", ["RX", "RY", "RZ"], -rotRange, rotRange, 1, [0, 0, 0], false);
      const scaleCtrls = addVec3Sliders("scale [sx,sy,sz]", kf, "scale", ["SX", "SY", "SZ"], 0.1, 4.0, 0.05, [1, 1, 1], true);
      const spaceSel = document.createElement("select");
      spaceSel.className = "insp-input";
      spaceSel.dataset.field = "space";
      const curSpace = kf.space === "root" ? "root" : "hand";
      for (const sp of BONE_SPACES) {
        const o = document.createElement("option");
        o.value = sp;
        o.textContent = sp;
        if (curSpace === sp) o.selected = true;
        spaceSel.appendChild(o);
      }
      spaceSel.addEventListener("change", () => {
        this._beforeMutate("select:bones:space");
        if (spaceSel.value === "root") kf.space = "root";
        else delete kf.space;
        this.cb.onMotionEdited();
        this.renderInspector();
      });
      addField("space", spaceSel);
      addSelect("ease", kf, "ease", EASINGS, "linear");

      const resetBtn = document.createElement("button");
      resetBtn.id = "btnResetBonePose";
      resetBtn.type = "button";
      resetBtn.className = "btn btn-sm";
      resetBtn.textContent = "0リセット";
      resetBtn.addEventListener("click", () => {
        this._beforeMutate(null);
        kf.pos = [0, 0, 0];
        kf.rot = [0, 0, 0];
        delete kf.scale;
        delete kf.space;
        for (const c of [...posCtrls, ...rotCtrls]) {
          c.range.value = "0";
          c.num.value = "0";
        }
        for (const c of scaleCtrls) {
          c.range.value = "1";
          c.num.value = "1";
        }
        spaceSel.value = "hand";
        this.cb.onMotionEdited();
      });
      addField("リセット", resetBtn);
      return;
    }

    if (tr === "sounds") {
      const item = this.motion.sounds?.[this.selected.index];
      if (!item) return;
      addText("id", item, "id");
      addNum("frame", item, "frame", 1, 0, this.motion.totalFrames, (f) => {
        this.selected.frame = f;
      });
      addText("sound", item, "sound");
      addNum("pitch", item, "pitch", 0.05, 0.1, 3.0);
      addNum("volume", item, "volume", 0.05, 0.0, 2.0);
      return;
    }

    const item = this.motion[tr]?.[this.selected.index];
    if (!item) return;
    addText("id", item, "id");
    const startInp = addNum("startFrame", item, "startFrame", 1, 0, this.motion.totalFrames, (sf) => {
      this.selected.startFrame = sf;
      if (sf > Number(item.endFrame)) {
        item.endFrame = sf;
        this.selected.endFrame = sf;
        endInp.value = String(sf);
      }
    });
    const endInp = addNum("endFrame", item, "endFrame", 1, 0, this.motion.totalFrames, (ef) => {
      this.selected.endFrame = ef;
      if (ef < Number(item.startFrame)) {
        item.startFrame = ef;
        this.selected.startFrame = ef;
        startInp.value = String(ef);
      }
    });

    if (tr === "trails") {
      addSelect("style", item, "style", TRAIL_STYLES, "crescent");
      addNum("width", item, "width", 0.02, 0.05, 3);
      addNum("radiusScale", item, "radiusScale", 0.05, 0.5, 2.2, null, 1.0);
      addOptionalNum("tiltDeg", item, "tiltDeg", 1, -90, 90, "自動");
      addNum("rollDeg", item, "rollDeg", 1, -180, 180, null, 0);
      addColor("color", item, "color");
      addColor("glow", item, "glow");
      addNum("pixelDensity", item, "pixelDensity", 1, 2, 32);
      addSelect("anchor", item, "anchor", ANCHORS, "weapon");
      addNum("arcDeg", item, "arcDeg", 5, 10, 360);
    } else if (tr === "particles") {
      addSelect("kind", item, "kind", PARTICLE_KINDS, "pixel_spark");
      addSelect("anchor", item, "anchor", ANCHORS, "weapon");
      addVec3("offset", item, "offset", 0.05);
      addNum("count", item, "count", 1, 1, 100);
      addNum("speed", item, "speed", 0.1, 0, 20);
      addNum("size", item, "size", 0.01, 0.02, 1);
      addColor("color", item, "color");
      addNum("gravity", item, "gravity", 0.05, -2, 5);
    } else if (tr === "hitboxes") {
      addText("shape", item, "shape");
      addVec3("offset", item, "offset", 0.05);
      addVec3("size", item, "size", 0.1);
      addNum("hitstopFrames", item, "hitstopFrames", 1, 0, 30);
    } else if (tr === "camera") {
      addVec3("offset", item, "offset", 0.05);
      addNum("yawDelta", item, "yawDelta", 1, -180, 180);
      addNum("pitchDelta", item, "pitchDelta", 1, -90, 90);
      addNum("rollDelta", item, "rollDelta", 1, -45, 45, null, 0);
      addNum("fovDelta", item, "fovDelta", 1, -45, 45);
      addNum("shake", item, "shake", 0.02, 0, 2);
      addSelect("ease", item, "ease", EASINGS, "easeInOutCubic");
    } else if (tr === "cutin") {
      addText("title", item, "title");
      addText("subtitle", item, "subtitle");
      addNum("barRatio", item, "barRatio", 0.01, 0.02, 0.35);
      addColor("accentColor", item, "accentColor");
      addNum("timeScale", item, "timeScale", 0.05, 0.1, 2);
      addSelect("cameraMode", item, "cameraMode", CAMERA_MODES, "hero_closeup");
    }
  }
}
