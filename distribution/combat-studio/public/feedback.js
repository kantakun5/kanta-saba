import { BONE_NAMES } from "/motion-eval.js";

const EASINGS = ["linear", "easeInQuad", "easeOutQuad", "easeInOutCubic", "easeOutCubic", "step"];
const PARTICLE_KINDS = ["pixel_spark", "pixel_slash", "pixel_ring", "pixel_cross", "pixel_charge", "pixel_burst"];
const ANCHORS = ["weapon", "body", "head", "root", "target", "origin"];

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
      return Number(this.selected.frame) || this.currentFrame;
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

  renderInspector() {
    const empty = this.dom.inspectorEmpty;
    const content = this.dom.inspectorContent;
    if (!this.motion || !this.selected) {
      empty.classList.remove("hidden");
      content.classList.add("hidden");
      content.innerHTML = "";
      return;
    }

    empty.classList.add("hidden");
    content.classList.remove("hidden");
    content.innerHTML = "";

    const tr = this.selected.track;
    const header = document.createElement("div");
    header.className = "insp-header";
    header.innerHTML = `<span class="insp-kind">${tr.toUpperCase()}</span><span class="label-muted">${this.selected.id || ""}</span>`;
    content.appendChild(header);

    const grid = document.createElement("div");
    grid.className = "insp-grid";
    content.appendChild(grid);

    const addField = (label, el) => {
      const lbl = document.createElement("label");
      lbl.className = "insp-label";
      lbl.textContent = label;
      grid.append(lbl, el);
    };

    const addNum = (label, obj, key, step = 1, min = -9999, max = 9999) => {
      const input = document.createElement("input");
      input.type = "number";
      input.step = String(step);
      input.min = String(min);
      input.max = String(max);
      input.className = "insp-input";
      input.value = String(obj[key] ?? 0);
      input.addEventListener("input", () => {
        const v = Number(input.value);
        if (Number.isFinite(v)) {
          obj[key] = step === 1 ? Math.round(v) : v;
          this.dom.feedbackTargetBadge.textContent = this.getTargetPrefix();
          this.cb.onMotionEdited();
        }
      });
      addField(label, input);
    };

    const addText = (label, obj, key) => {
      const input = document.createElement("input");
      input.type = "text";
      input.className = "insp-input";
      input.value = String(obj[key] ?? "");
      input.addEventListener("input", () => {
        obj[key] = input.value;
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
        obj[key] = input.value;
        this.cb.onMotionEdited();
      });
      addField(label, input);
    };

    const addSelect = (label, obj, key, options) => {
      const sel = document.createElement("select");
      sel.className = "insp-input";
      for (const opt of options) {
        const o = document.createElement("option");
        o.value = opt;
        o.textContent = opt;
        if (obj[key] === opt) o.selected = true;
        sel.appendChild(o);
      }
      sel.addEventListener("change", () => {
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
            obj[key][i] = v;
            this.cb.onMotionEdited();
          }
        });
        wrap.appendChild(inp);
      }
      addField(label, wrap);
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
        this.selected.bone = boneSel.value;
        this.selected.id = boneSel.value;
        this.dom.feedbackTargetBadge.textContent = this.getTargetPrefix();
        this.renderInspector();
      });
      addField("ボーン", boneSel);

      const boneList = this.motion.bones?.[this.selected.bone] || [];
      let kf = boneList.find((k) => Number(k.frame) === Number(this.selected.frame));
      if (!kf) {
        const msg = document.createElement("div");
        msg.className = "label-muted";
        msg.textContent = `${this.selected.frame}F にはこのボーンのキーがありません`;
        content.appendChild(msg);
        return;
      }
      addNum("frame", kf, "frame", 1, 0, this.motion.totalFrames);
      addVec3("pos [x,y,z]", kf, "pos", 0.02);
      addVec3("rot [rx,ry,rz]", kf, "rot", 1);
      addSelect("ease", kf, "ease", EASINGS);
      return;
    }

    if (tr === "sounds") {
      const item = this.motion.sounds?.[this.selected.index];
      if (!item) return;
      addText("id", item, "id");
      addNum("frame", item, "frame", 1, 0, this.motion.totalFrames);
      addText("sound", item, "sound");
      addNum("pitch", item, "pitch", 0.05, 0.1, 3.0);
      addNum("volume", item, "volume", 0.05, 0.0, 2.0);
      return;
    }

    const item = this.motion[tr]?.[this.selected.index];
    if (!item) return;
    addText("id", item, "id");
    addNum("startFrame", item, "startFrame", 1, 0, this.motion.totalFrames);
    addNum("endFrame", item, "endFrame", 1, 0, this.motion.totalFrames);

    if (tr === "trails") {
      addNum("width", item, "width", 0.02, 0.05, 3);
      addColor("color", item, "color");
      addColor("glow", item, "glow");
      addNum("pixelDensity", item, "pixelDensity", 1, 2, 32);
      addSelect("anchor", item, "anchor", ANCHORS);
      addNum("arcDeg", item, "arcDeg", 5, 10, 360);
    } else if (tr === "particles") {
      addSelect("kind", item, "kind", PARTICLE_KINDS);
      addSelect("anchor", item, "anchor", ANCHORS);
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
      addNum("fovDelta", item, "fovDelta", 1, -45, 45);
      addNum("shake", item, "shake", 0.02, 0, 2);
      addSelect("ease", item, "ease", EASINGS);
    } else if (tr === "cutin") {
      addText("title", item, "title");
      addText("subtitle", item, "subtitle");
      addNum("barRatio", item, "barRatio", 0.01, 0.02, 0.35);
      addColor("accentColor", item, "accentColor");
      addNum("timeScale", item, "timeScale", 0.05, 0.1, 2);
      addSelect("cameraMode", item, "cameraMode", ["hero_closeup", "shoulder", "normal"]);
    }
  }
}
