import { BONE_NAMES, TRACK_DEFS, clamp } from "/motion-eval.js";

export class CombatTimelineUI {
  constructor(dom, callbacks) {
    this.dom = dom;
    this.cb = callbacks;
    this.motion = null;
    this.currentFrame = 0;
    this.selected = null;
    this.loopA = 0;
    this.loopB = null;
    this.loopEnabled = false;
    this.muted = new Set();
    this.solo = new Set();
    this.bonesExpanded = false;
    this._draggingRuler = false;

    this._buildHeaders();
    this._bindRulerDrag();
  }

  getTrackVisibility() {
    const hasSolo = this.solo.size > 0;
    const vis = {};
    for (const tr of TRACK_DEFS) {
      if (hasSolo) {
        vis[tr.key] = this.solo.has(tr.key) && !this.muted.has(tr.key);
      } else {
        vis[tr.key] = !this.muted.has(tr.key);
      }
    }
    return vis;
  }

  toggleBoneRows(force) {
    this.bonesExpanded = typeof force === "boolean" ? force : !this.bonesExpanded;
    this._buildHeaders();
    this.renderLanes();
    if (this.cb.onBoneRowsToggle) this.cb.onBoneRowsToggle(this.bonesExpanded);
    return this.bonesExpanded;
  }

  _buildHeaders() {
    this.dom.trackHeaders.innerHTML = "";
    this.headerButtons = {};
    this.boneSubHeaders = {};

    const spacer = document.createElement("div");
    spacer.className = "track-headers-spacer";
    spacer.textContent = "TRACKS";
    this.dom.trackHeaders.appendChild(spacer);

    for (const tr of TRACK_DEFS) {
      const row = document.createElement("div");
      row.className = "track-header-row";
      row.dataset.track = tr.key;
      row.title = `${tr.label} (${tr.key})`;

      const labelWrap = document.createElement("div");
      labelWrap.className = "track-label-wrap";

      if (tr.key === "bones") {
        const expandBtn = document.createElement("button");
        expandBtn.id = "btnToggleBoneRows";
        expandBtn.type = "button";
        expandBtn.className = "bone-expand-btn";
        expandBtn.textContent = this.bonesExpanded ? "▾" : "▸";
        expandBtn.title = "13ボーン個別行を展開/折畳";
        expandBtn.setAttribute("aria-expanded", String(this.bonesExpanded));
        expandBtn.addEventListener("click", (e) => {
          e.stopPropagation();
          this.toggleBoneRows();
        });
        labelWrap.appendChild(expandBtn);
      }

      const label = document.createElement("span");
      label.className = "track-label";
      label.textContent = tr.label;
      label.title = `${tr.label} (${tr.key})`;
      label.style.borderLeft = `3px solid ${tr.color}`;
      label.style.paddingLeft = "6px";
      labelWrap.appendChild(label);

      const ms = document.createElement("div");
      ms.className = "track-ms";

      const addBtn = document.createElement("button");
      addBtn.type = "button";
      addBtn.className = "ms-btn track-add-btn";
      addBtn.textContent = "+";
      addBtn.title = `${tr.label} を現在フレームに追加`;
      addBtn.dataset.track = tr.key;
      addBtn.addEventListener("click", (e) => {
        e.stopPropagation();
        if (this.cb.onAddEvent) this.cb.onAddEvent(tr.key);
      });

      const muteBtn = document.createElement("button");
      muteBtn.type = "button";
      muteBtn.className = "ms-btn mute";
      muteBtn.textContent = "M";
      muteBtn.title = `${tr.label} ミュート`;
      muteBtn.dataset.track = tr.key;
      muteBtn.dataset.action = "mute";
      muteBtn.setAttribute("aria-pressed", "false");
      muteBtn.addEventListener("click", () => this.toggleMute(tr.key));

      const soloBtn = document.createElement("button");
      soloBtn.type = "button";
      soloBtn.className = "ms-btn solo";
      soloBtn.textContent = "S";
      soloBtn.title = `${tr.label} ソロ`;
      soloBtn.dataset.track = tr.key;
      soloBtn.dataset.action = "solo";
      soloBtn.setAttribute("aria-pressed", "false");
      soloBtn.addEventListener("click", () => this.toggleSolo(tr.key));

      ms.append(addBtn, muteBtn, soloBtn);
      row.append(labelWrap, ms);
      this.dom.trackHeaders.appendChild(row);
      this.headerButtons[tr.key] = { muteBtn, soloBtn, addBtn };

      if (tr.key === "bones" && this.bonesExpanded) {
        for (const bone of BONE_NAMES) {
          const subRow = document.createElement("div");
          const isSelBone = this.selected?.track === "bones" && this.selected?.bone === bone;
          subRow.className = `track-header-row bone-sub-row${isSelBone ? " selected-bone" : ""}`;
          subRow.dataset.bone = bone;

          const subLabel = document.createElement("span");
          subLabel.className = "track-label bone-sub-label";
          subLabel.textContent = bone;
          subLabel.title = `ボーン選択: ${bone}`;
          subLabel.addEventListener("click", () => {
            if (this.cb.onSelectBone) this.cb.onSelectBone(bone);
          });

          const subAdd = document.createElement("button");
          subAdd.type = "button";
          subAdd.className = "ms-btn track-add-btn bone-sub-add-btn";
          subAdd.textContent = "+";
          subAdd.title = `${bone} に現在Fのキーを追加`;
          subAdd.dataset.track = "bones";
          subAdd.dataset.bone = bone;
          subAdd.addEventListener("click", (e) => {
            e.stopPropagation();
            if (this.cb.onAddEvent) this.cb.onAddEvent("bones", { bone });
          });

          subRow.append(subLabel, subAdd);
          this.dom.trackHeaders.appendChild(subRow);
          this.boneSubHeaders[bone] = subRow;
        }
      }
    }
    this._syncHeaderStates();
  }

  toggleMute(trackKey) {
    if (this.muted.has(trackKey)) this.muted.delete(trackKey);
    else this.muted.add(trackKey);
    this._syncHeaderStates();
    this.renderLanes();
    this.cb.onVisibilityChange(this.getTrackVisibility());
  }

  toggleSolo(trackKey) {
    if (this.solo.has(trackKey)) this.solo.delete(trackKey);
    else this.solo.add(trackKey);
    this._syncHeaderStates();
    this.renderLanes();
    this.cb.onVisibilityChange(this.getTrackVisibility());
  }

  _syncHeaderStates() {
    for (const tr of TRACK_DEFS) {
      const { muteBtn, soloBtn } = this.headerButtons[tr.key];
      const m = this.muted.has(tr.key);
      const s = this.solo.has(tr.key);
      muteBtn.classList.toggle("active", m);
      muteBtn.setAttribute("aria-pressed", String(m));
      soloBtn.classList.toggle("active", s);
      soloBtn.setAttribute("aria-pressed", String(s));
    }
  }

  _syncBoneSubHeaderHighlight() {
    if (!this.bonesExpanded) return;
    for (const bone of BONE_NAMES) {
      const row = this.boneSubHeaders[bone];
      if (!row) continue;
      const isSel = this.selected?.track === "bones" && this.selected?.bone === bone;
      row.classList.toggle("selected-bone", isSel);
    }
  }

  _bindRulerDrag() {
    const frameFromClientX = (clientX) => {
      if (!this.motion) return 0;
      const rect = (this.dom.rulerTicks || this.dom.frameRuler).getBoundingClientRect();
      const ratio = clamp((clientX - rect.left) / Math.max(1, rect.width), 0, 1);
      return Math.round(ratio * Math.max(1, this.motion.totalFrames));
    };

    this.dom.frameRuler.addEventListener("pointerdown", (e) => {
      this._draggingRuler = true;
      this.dom.frameRuler.setPointerCapture(e.pointerId);
      this.cb.onScrubFrame(frameFromClientX(e.clientX));
    });
    this.dom.frameRuler.addEventListener("pointermove", (e) => {
      if (!this._draggingRuler) return;
      this.cb.onScrubFrame(frameFromClientX(e.clientX));
    });
    const endDrag = () => {
      this._draggingRuler = false;
    };
    this.dom.frameRuler.addEventListener("pointerup", endDrag);
    this.dom.frameRuler.addEventListener("pointercancel", endDrag);
  }

  setMotion(motion) {
    this.motion = motion;
    this.loopA = 0;
    this.loopB = motion ? motion.totalFrames : 0;
    this.renderRuler();
    this.renderLanes();
    this.setPlayhead(this.currentFrame);
    this.updateAbBracket();
  }

  setSelected(sel) {
    this.selected = sel;
    this._syncBoneSubHeaderHighlight();
    this.renderLanes();
  }

  setAbLoop(a, b, enabled) {
    this.loopA = a;
    this.loopB = b;
    this.loopEnabled = enabled;
    this.updateAbBracket();
  }

  updateAbBracket() {
    if (!this.motion) return;
    const total = Math.max(1, this.motion.totalFrames);
    const a = clamp(this.loopA ?? 0, 0, total);
    const b = clamp(this.loopB ?? total, 0, total);
    const lo = Math.min(a, b);
    const hi = Math.max(a, b);

    this.dom.abRangeText.textContent = `A:${lo}F / B:${hi}F`;
    if (this.loopEnabled || (lo > 0 || hi < total)) {
      this.dom.abBracket.classList.remove("hidden");
      this.dom.abBracket.style.left = `${(lo / total) * 100}%`;
      this.dom.abBracket.style.width = `${Math.max(1, ((hi - lo) / total) * 100)}%`;
      this.dom.abBracket.style.opacity = this.loopEnabled ? "1" : "0.45";
    } else {
      this.dom.abBracket.classList.add("hidden");
    }
  }

  setPlayhead(frame) {
    this.currentFrame = frame;
    if (!this.motion) return;
    const total = Math.max(1, this.motion.totalFrames);
    const pct = clamp(frame / total, 0, 1) * 100;
    this.dom.playhead.style.left = `${pct}%`;
  }

  renderRuler() {
    if (!this.motion) return;
    this.dom.rulerTicks.innerHTML = "";
    const total = Math.max(1, this.motion.totalFrames);
    const step = total <= 30 ? 2 : 5;
    const majorEvery = 10;
    for (let f = 0; f <= total; f += 1) {
      if (f % step !== 0 && f !== total) continue;
      const pct = (f / total) * 100;
      const tick = document.createElement("div");
      const isMajor = f % majorEvery === 0 || f === total;
      tick.className = `ruler-tick${isMajor ? " major" : ""}`;
      tick.style.left = `${pct}%`;
      this.dom.rulerTicks.appendChild(tick);

      if (isMajor) {
        const lbl = document.createElement("span");
        lbl.className = "ruler-label";
        lbl.style.left = `${pct}%`;
        lbl.textContent = `${f}`;
        this.dom.rulerTicks.appendChild(lbl);
      }
    }
  }

  _attachPointDrag(el, laneInner, total, initialFrame, onDragMove, onDragEnd, onClick, onDragStart = null, coalesceKey = "timeline-drag") {
    let dragState = null;
    el.addEventListener("pointerdown", (e) => {
      if (e.button !== 0) return;
      e.stopPropagation();
      if (onDragStart) onDragStart(initialFrame);
      const laneW = Math.max(1, laneInner.getBoundingClientRect().width);
      dragState = {
        startX: e.clientX,
        origFrame: initialFrame,
        curFrame: initialFrame,
        laneW,
        moved: false,
      };
      el.setPointerCapture(e.pointerId);
    });
    el.addEventListener("pointermove", (e) => {
      if (!dragState) return;
      const dx = e.clientX - dragState.startX;
      if (!dragState.moved && Math.abs(dx) < 3) return;
      if (!dragState.moved) {
        dragState.moved = true;
        if (this.cb.onBeforeMutate) this.cb.onBeforeMutate(coalesceKey);
      }
      const df = Math.round((dx / dragState.laneW) * total);
      const nextFrame = clamp(dragState.origFrame + df, 0, total);
      if (nextFrame !== dragState.curFrame) {
        const prevFrame = dragState.curFrame;
        dragState.curFrame = nextFrame;
        el.style.left = `${(nextFrame / total) * 100}%`;
        el.dataset.frame = String(nextFrame);
        onDragMove(prevFrame, nextFrame);
      }
    });
    const finish = (e) => {
      if (!dragState) return;
      const st = dragState;
      dragState = null;
      try { el.releasePointerCapture(e.pointerId); } catch {}
      if (st.moved) {
        onDragEnd(st.curFrame);
      } else {
        onClick();
      }
    };
    el.addEventListener("pointerup", finish);
    el.addEventListener("pointercancel", finish);
  }

  _attachSpanDrag(bar, laneInner, total, item, trKey, idx, sf, ef) {
    let dragState = null;
    bar.addEventListener("pointerdown", (e) => {
      if (e.button !== 0) return;
      e.stopPropagation();
      let mode = "move";
      if (e.target.classList.contains("bar-handle-l")) mode = "resize-l";
      else if (e.target.classList.contains("bar-handle-r")) mode = "resize-r";
      const laneW = Math.max(1, laneInner.getBoundingClientRect().width);
      dragState = {
        mode,
        startX: e.clientX,
        origStart: Number(item.startFrame) || sf,
        origEnd: Number(item.endFrame) || ef,
        laneW,
        moved: false,
      };
      bar.setPointerCapture(e.pointerId);
    });
    bar.addEventListener("pointermove", (e) => {
      if (!dragState) return;
      const dx = e.clientX - dragState.startX;
      if (!dragState.moved && Math.abs(dx) < 3) return;
      if (!dragState.moved) {
        dragState.moved = true;
        if (this.cb.onBeforeMutate) this.cb.onBeforeMutate(`timeline-drag:${trKey}:${item.id || idx}`);
      }
      const df = Math.round((dx / dragState.laneW) * total);
      let nextStart = dragState.origStart;
      let nextEnd = dragState.origEnd;
      if (dragState.mode === "move") {
        const dur = Math.max(0, dragState.origEnd - dragState.origStart);
        nextStart = clamp(dragState.origStart + df, 0, Math.max(0, total - dur));
        nextEnd = nextStart + dur;
      } else if (dragState.mode === "resize-l") {
        nextStart = clamp(dragState.origStart + df, 0, dragState.origEnd);
      } else {
        nextEnd = clamp(dragState.origEnd + df, dragState.origStart, total);
      }
      item.startFrame = nextStart;
      item.endFrame = nextEnd;
      bar.style.left = `${(nextStart / total) * 100}%`;
      bar.style.width = `${Math.max(2.2, ((nextEnd - nextStart) / total) * 100)}%`;
      bar.title = `${item.id} (${nextStart}F〜${nextEnd}F)`;
      if (this.cb.onTimelineMutated) {
        this.cb.onTimelineMutated({
          track: trKey,
          id: item.id || `${trKey}_${idx}`,
          index: idx,
          startFrame: nextStart,
          endFrame: nextEnd,
        }, { live: true });
      }
    });
    const finish = (e) => {
      if (!dragState) return;
      const st = dragState;
      dragState = null;
      try { bar.releasePointerCapture(e.pointerId); } catch {}
      const sel = {
        track: trKey,
        id: item.id || `${trKey}_${idx}`,
        index: idx,
        startFrame: Number(item.startFrame),
        endFrame: Number(item.endFrame),
      };
      if (st.moved) {
        if (this.cb.onTimelineMutated) this.cb.onTimelineMutated(sel, { live: false });
      } else {
        this.cb.onSelectEvent(sel);
      }
    };
    bar.addEventListener("pointerup", finish);
    bar.addEventListener("pointercancel", finish);
  }

  renderLanes() {
    if (!this.motion) return;
    const total = Math.max(1, this.motion.totalFrames);
    const vis = this.getTrackVisibility();
    this.dom.trackLanes.innerHTML = "";

    for (const tr of TRACK_DEFS) {
      const lane = document.createElement("div");
      lane.className = `track-lane${vis[tr.key] ? "" : " dimmed"}`;
      lane.dataset.track = tr.key;

      const laneInner = document.createElement("div");
      laneInner.className = "track-lane-inner";
      lane.appendChild(laneInner);

      if (tr.key === "bones") {
        const frameMap = new Map();
        for (const bone of BONE_NAMES) {
          const kfs = this.motion.bones?.[bone] || [];
          for (let idx = 0; idx < kfs.length; idx += 1) {
            const f = Number(kfs[idx].frame);
            if (!frameMap.has(f)) frameMap.set(f, { bone, index: idx });
          }
        }
        for (const [f, info] of frameMap.entries()) {
          const d = document.createElement("div");
          const isSel = this.selected?.track === "bones" && Number(this.selected?.frame) === f;
          d.className = `track-diamond${isSel ? " selected" : ""}`;
          d.style.left = `${clamp(f / total, 0, 1) * 100}%`;
          d.style.background = (this.motion.keyFrames || []).includes(f) ? "#facc15" : tr.color;
          d.title = `骨格キーフレーム ${f}F (${info.bone})`;
          d.dataset.track = "bones";
          d.dataset.frame = String(f);
          let draggedRefs = [];
          this._attachPointDrag(
            d,
            laneInner,
            total,
            f,
            (_prevF, nextF) => {
              for (const ref of draggedRefs) {
                ref.kf.frame = nextF;
              }
              d.title = `骨格キーフレーム ${nextF}F (${info.bone})`;
              if (this.cb.onTimelineMutated) {
                this.cb.onTimelineMutated({ track: "bones", id: info.bone, bone: info.bone, index: info.index, frame: nextF }, { live: true });
              }
            },
            (finalF) => {
              for (const b of BONE_NAMES) {
                if (Array.isArray(this.motion.bones?.[b])) {
                  this.motion.bones[b].sort((a, c) => Number(a.frame) - Number(c.frame));
                }
              }
              const selBone = this.selected?.track === "bones" ? this.selected.bone : info.bone;
              const matchedRef = draggedRefs.find((r) => r.bone === selBone) || draggedRefs[0];
              const newIdx = matchedRef
                ? (this.motion.bones?.[selBone] || []).indexOf(matchedRef.kf)
                : (this.motion.bones?.[selBone] || []).findIndex((k) => Number(k.frame) === finalF);
              draggedRefs = [];
              if (this.cb.onTimelineMutated) {
                this.cb.onTimelineMutated({ track: "bones", id: selBone, bone: selBone, index: Math.max(0, newIdx), frame: finalF }, { live: false });
              }
            },
            () => {
              draggedRefs = [];
              this.cb.onSelectEvent({
                track: "bones",
                id: info.bone,
                bone: info.bone,
                index: info.index,
                frame: f,
              });
            },
            (initF) => {
              draggedRefs = [];
              for (const b of BONE_NAMES) {
                for (const kf of this.motion.bones?.[b] || []) {
                  if (Number(kf.frame) === initF) {
                    draggedRefs.push({ bone: b, kf });
                  }
                }
              }
            },
            `timeline-drag:bones:${info.bone}:${f}`
          );
          laneInner.appendChild(d);
        }
        this.dom.trackLanes.appendChild(lane);

        if (this.bonesExpanded) {
          for (const bone of BONE_NAMES) {
            const subLane = document.createElement("div");
            subLane.className = `track-lane bone-sub-lane${vis.bones ? "" : " dimmed"}`;
            subLane.dataset.track = "bones";
            subLane.dataset.bone = bone;
            const subInner = document.createElement("div");
            subInner.className = "track-lane-inner";
            subLane.appendChild(subInner);

            const kfs = this.motion.bones?.[bone] || [];
            kfs.forEach((kf, idx) => {
              const f = Number(kf.frame) || 0;
              const d = document.createElement("div");
              const isSel = this.selected?.track === "bones"
                && this.selected?.bone === bone
                && Number(this.selected?.frame) === f;
              d.className = `track-diamond${isSel ? " selected" : ""}`;
              d.style.left = `${clamp(f / total, 0, 1) * 100}%`;
              d.style.background = (this.motion.keyFrames || []).includes(f) ? "#facc15" : "#93c5fd";
              d.title = `${bone} (${f}F)`;
              d.dataset.track = "bones";
              d.dataset.bone = bone;
              d.dataset.frame = String(f);
              this._attachPointDrag(
                d,
                subInner,
                total,
                f,
                (_prevF, nextF) => {
                  kf.frame = nextF;
                  d.title = `${bone} (${nextF}F)`;
                  if (this.cb.onTimelineMutated) {
                    this.cb.onTimelineMutated({ track: "bones", id: bone, bone, index: idx, frame: nextF }, { live: true });
                  }
                },
                (finalF) => {
                  this.motion.bones[bone].sort((a, b) => Number(a.frame) - Number(b.frame));
                  const newIdx = this.motion.bones[bone].indexOf(kf);
                  if (this.cb.onTimelineMutated) {
                    this.cb.onTimelineMutated({ track: "bones", id: bone, bone, index: Math.max(0, newIdx), frame: finalF }, { live: false });
                  }
                },
                () => {
                  this.cb.onSelectEvent({ track: "bones", id: bone, bone, index: idx, frame: f });
                },
                null,
                `timeline-drag:bones:${bone}:${idx}`
              );
              subInner.appendChild(d);
            });
            this.dom.trackLanes.appendChild(subLane);
          }
        }
        continue;
      }

      if (tr.key === "sounds") {
        const list = this.motion.sounds || [];
        list.forEach((se, idx) => {
          const f = Number(se.frame) || 0;
          const d = document.createElement("div");
          const isSel = this.selected?.track === "sounds" && this.selected?.index === idx;
          d.className = `track-diamond${isSel ? " selected" : ""}`;
          d.style.left = `${clamp(f / total, 0, 1) * 100}%`;
          d.style.background = tr.color;
          d.title = `${se.id} (${f}F): ${se.sound}`;
          d.dataset.track = "sounds";
          d.dataset.id = se.id;
          d.dataset.index = String(idx);
          this._attachPointDrag(
            d,
            laneInner,
            total,
            f,
            (_prevF, nextF) => {
              se.frame = nextF;
              d.title = `${se.id} (${nextF}F): ${se.sound}`;
              if (this.cb.onTimelineMutated) {
                this.cb.onTimelineMutated({ track: "sounds", id: se.id, index: idx, frame: nextF }, { live: true });
              }
            },
            (finalF) => {
              this.motion.sounds.sort((a, b) => Number(a.frame) - Number(b.frame));
              const newIdx = this.motion.sounds.indexOf(se);
              if (this.cb.onTimelineMutated) {
                this.cb.onTimelineMutated({ track: "sounds", id: se.id, index: Math.max(0, newIdx), frame: finalF }, { live: false });
              }
            },
            () => {
              this.cb.onSelectEvent({ track: "sounds", id: se.id, index: idx, frame: f });
            },
            null,
            `timeline-drag:sounds:${se.id || idx}`
          );
          laneInner.appendChild(d);
        });
      } else {
        const list = this.motion[tr.key] || [];
        const entries = list.map((item, idx) => {
          const sf = clamp(Number(item.startFrame) || 0, 0, total);
          const ef = clamp(Number(item.endFrame) || sf, sf, total);
          return { item, idx, sf, ef, subLane: 0 };
        });
        const sorted = [...entries].sort((a, b) => (a.sf - b.sf) || (a.ef - b.ef) || (a.idx - b.idx));
        const laneEnds = [];
        for (const entry of sorted) {
          let assigned = -1;
          for (let l = 0; l < laneEnds.length; l += 1) {
            if (laneEnds[l] < entry.sf) {
              assigned = l;
              laneEnds[l] = entry.ef;
              break;
            }
          }
          if (assigned === -1) {
            assigned = laneEnds.length;
            laneEnds.push(entry.ef);
          }
          entry.subLane = assigned;
        }
        const useSubLanes = laneEnds.length >= 2;

        for (const entry of entries) {
          const { item, idx, sf, ef, subLane } = entry;
          const leftPct = (sf / total) * 100;
          const widthPct = Math.max(2.2, ((ef - sf) / total) * 100);

          const bar = document.createElement("div");
          const isSel = this.selected?.track === tr.key && this.selected?.index === idx;
          const subClass = useSubLanes ? (subLane % 2 === 0 ? " sub-top" : " sub-bot") : "";
          bar.className = `track-bar${subClass}${isSel ? " selected" : ""}`;
          bar.style.left = `${leftPct}%`;
          bar.style.width = `${widthPct}%`;
          bar.style.background = item.color || item.accentColor || tr.color;
          bar.title = `${item.id} (${sf}F〜${ef}F)`;
          bar.dataset.track = tr.key;
          bar.dataset.id = item.id || `${tr.key}_${idx}`;
          bar.dataset.index = String(idx);

          const handleL = document.createElement("span");
          handleL.className = "bar-handle-l";
          handleL.title = "開始フレーム変更";
          const handleR = document.createElement("span");
          handleR.className = "bar-handle-r";
          handleR.title = "終了フレーム変更";
          bar.append(handleL, document.createTextNode(item.id || `${tr.key}_${idx}`), handleR);

          this._attachSpanDrag(bar, laneInner, total, item, tr.key, idx, sf, ef);
          laneInner.appendChild(bar);
        }
      }

      this.dom.trackLanes.appendChild(lane);
    }
  }
}
