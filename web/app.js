
"use strict";

/* The page only shows things and sends form values to the Java server (WebApp.java).
   All the calculations happen in the Java classes. */

// Typical wattages for the demo. Check the label on your own appliance for the exact value.
const PRESETS = [
  { name: "Air conditioner", watts: 1500, hours: 4 },
  { name: "Ceiling fan", watts: 75, hours: 8 },
  { name: "LED bulb", watts: 9, hours: 6 },
  { name: "Tube light", watts: 40, hours: 6 },
  { name: "Refrigerator", watts: 150, hours: 8, tip: "A fridge compressor runs only part of the day, so about 8 hours is a good estimate." },
  { name: "Television", watts: 100, hours: 4 },
  { name: "Washing machine", watts: 500, hours: 1 },
  { name: "Water heater (geyser)", watts: 2000, hours: 1 },
  { name: "Laptop", watts: 60, hours: 4 },
];

// The household from the project plan: 324.3 units
const SAMPLE_HOUSEHOLD = [
  { name: "Air conditioner", watts: 1500, hours: 4, quantity: 1 },
  { name: "Ceiling fan", watts: 75, hours: 10, quantity: 3 },
  { name: "Tube light", watts: 40, hours: 6, quantity: 4 },
  { name: "Refrigerator", watts: 150, hours: 8, quantity: 1 },
  { name: "Television", watts: 100, hours: 4, quantity: 1 },
];

const $ = (id) => document.getElementById(id);

let state = null;
let whatIfResult = null;
let draftSlabs = [];
let seasonalResult = null;
let todResult = null;
let authToken = localStorage.getItem("electricity_token") || "";

/* ---------- talking to the server ---------- */

async function api(path, params) {
  const headers = {};
  if (params) {
    headers["Content-Type"] = "application/x-www-form-urlencoded";
  }
  if (authToken) {
    headers["Authorization"] = "Bearer " + authToken;
  }

  const options = {
    method: params ? "POST" : "GET",
    headers,
    ...(params ? { body: new URLSearchParams(params) } : {})
  };

  let response;

  try {
    response = await fetch(path, options);
  } catch (e) {
    throw new Error("Cannot reach the server. Check that it is still running.");
  }

  let data;
  try {
    data = await response.json();
  } catch (e) {
    // A plain-text reply (e.g. "Not found") usually means the server is an older
    // build that doesn't have this feature yet.
    throw new Error(
      response.status === 404
        ? "The server doesn't know this feature yet. Close the app and start it again with Run.bat."
        : `Unexpected reply from the server (status ${response.status}).`
    );
  }

  if (!response.ok) {
    throw new Error(data.error || "Something went wrong");
  }

  return data;
}

async function run(task) {
  try {
    await task();
  } catch (e) {
    toast(e.message, true);
  }
}

function setState(newState) {
  state = newState;
  whatIfResult = null;
  seasonalResult = null;
  todResult = null;

  loadDraftFromTariff();
  render();

  // The server adds a notice when a budget alert email was just sent (or failed)
  if (newState.notice) toast(newState.notice, newState.noticeError);
}

/* ---------- small helpers ---------- */

function h(tag, attrs, ...kids) {
  const node = document.createElement(tag);

  for (const [key, value] of Object.entries(attrs || {})) {
    if (value === false || value === null || value === undefined) continue;

    if (key === "class") {
      node.className = value;
    } else if (key.startsWith("on")) {
      node.addEventListener(key.slice(2), value);
    } else {
      node.setAttribute(key, value);
    }
  }

  for (const kid of kids) {
    if (kid === null || kid === undefined || kid === false) continue;
    node.append(kid instanceof Node ? kid : document.createTextNode(String(kid)));
  }

  return node;
}

const inr = (n) =>
  "₹" + Number(n).toLocaleString("en-IN", {
    minimumFractionDigits: 2,
    maximumFractionDigits: 2
  });

const units = (n) => Number(n).toFixed(1);

const num = (n) =>
  Number.isInteger(n) ? String(n) : String(Number(n.toFixed(2)));

const label = (a) =>
  a.quantity > 1 ? `${a.name} (×${a.quantity})` : a.name;

let toastTimer;

function toast(message, isError = false) {
  const box = $("toast");

  // An open <dialog> sits above everything else, so move the toast inside it
  // while the login box is showing (otherwise login errors are hidden).
  const modal = document.querySelector("dialog[open]");
  const host = modal || document.body;
  if (box.parentNode !== host) host.append(box);

  box.textContent = message;
  box.className = "show" + (isError ? " error" : "");

  clearTimeout(toastTimer);

  toastTimer = setTimeout(() => {
    box.className = "";
  }, 3800);
}

function emptyNote() {
  return h(
    "div",
    {},
    h("p", { class: "empty" }, "No appliances yet."),
    h(
      "button",
      {
        class: "btn btn-primary",
        type: "button",
        onclick: () => showView("appliances")
      },
      "Add an appliance"
    )
  );
}

/* ---------- the odometer ---------- */

const DIGITS = 6;

function buildOdometer() {
  const box = $("odometer");

  for (let i = 0; i < DIGITS; i++) {
    const strip = h("span", { class: "strip" });

    for (let d = 0; d <= 9; d++) {
      strip.append(h("span", {}, String(d)));
    }

    box.append(
      h(
        "span",
        { class: "digit" + (i === DIGITS - 1 ? " tenths" : "") },
        strip
      )
    );

    if (i === DIGITS - 2) {
      box.append(h("span", { class: "point" }, "."));
    }
  }
}

function setOdometer(value) {
  const tenths = Math.round(Math.min(Math.max(value, 0), 99999.9) * 10);
  const text = String(tenths).padStart(DIGITS, "0");

  document.querySelectorAll("#odometer .strip").forEach((strip, i) => {
    strip.style.transform = `translateY(-${Number(text[i]) * 10}%)`;
  });

  $("odometer").setAttribute("aria-label", `${units(value)} kilowatt-hours`);
}

/* ---------- drawing the page ---------- */

function render() {
  setOdometer(state.totalUnits);

  $("bill").textContent = inr(state.totalBill);

  const empty = state.appliances.length === 0;

  $("downloadBtn").classList.toggle("disabled", empty);
  $("downloadBtn").setAttribute("aria-disabled", String(empty));

  renderUserStatus();
  renderAlerts();
  renderOverview();
  renderAppliances();
  renderBreakdown();
  renderSavings();
  renderWhatIf();
  renderSlabRows();
  renderSeasonalAvailability();
  renderTodAvailability();
  renderCarbon();
  renderHistory();
}

function renderUserStatus() {
  if (!state || !state.user) return;
  const isCustom = state.user.username !== "demo";
  $("userNameDisplay").textContent = state.user.fullName || state.user.username;
  const roleEl = $("userRoleBadge");
  if (roleEl) {
    const u = state.user.username;
    roleEl.textContent = !isCustom ? "Demo account" : u.includes("@") ? u : `@${u}`;
  }
  const avatarEl = $("userAvatar");
  if (avatarEl) {
    avatarEl.textContent = (state.user.fullName ? state.user.fullName[0] : (state.user.username ? state.user.username[0] : "👤")).toUpperCase();
  }
  $("logoutBtn").hidden = false;
  $("deleteAccountBtn").hidden = !isCustom; // the shared demo account can't be deleted
  $("authBtn").textContent = "Switch Account";
}

function renderOverview() {
  if (!state) return;

  // 1. KPI Cards
  const kpiBill = $("kpiBillVal");
  if (kpiBill) {
    kpiBill.textContent = inr(state.totalBill);
    $("kpiBillDaily").textContent = `Avg ₹${(state.totalBill / 30).toFixed(2)} / day`;
  }

  const kpiUnits = $("kpiUnitsVal");
  if (kpiUnits) {
    kpiUnits.textContent = `${units(state.totalUnits)} kWh`;
    const count = state.appliances ? state.appliances.length : 0;
    $("kpiAppliancesCount").textContent = `Across ${count} appliance${count === 1 ? "" : "s"}`;
  }

  const kpiEco = $("kpiEcoGrade");
  if (kpiEco) {
    if (state.carbon) {
      kpiEco.textContent = `Grade ${state.carbon.grade} (${state.carbon.greenScore}/100)`;
      $("kpiEcoEmissions").textContent = `${num(state.carbon.monthlyCo2Kg)} kg CO₂ emissions`;
    } else {
      kpiEco.textContent = `Grade --`;
      $("kpiEcoEmissions").textContent = `0 kg CO₂ emissions`;
    }
  }

  const kpiSavings = $("kpiSavingsVal");
  if (kpiSavings) {
    const sug = state.suggestions || [];
    const topSaving = sug.length > 0 ? sug[0].perMonth : 0;
    kpiSavings.textContent = topSaving > 0 ? `${inr(topSaving)} / mo` : "₹0.00 / mo";
    $("kpiSavingsTip").textContent = sug.length > 0
      ? `${sug.length} energy tips available`
      : "View suggestions →";
  }

  // 2. Top Consuming Appliances
  const topBox = $("overviewTopAppliances");
  if (topBox) {
    topBox.replaceChildren();
    if (!state.appliances || state.appliances.length === 0) {
      topBox.append(
        h("p", { class: "empty", style: "margin: 0.5rem 0;" }, "No appliances registered yet."),
        h("button", {
          class: "btn btn-sm btn-primary",
          type: "button",
          onclick: () => showView("appliances")
        }, "+ Add First Appliance")
      );
    } else {
      const sorted = [...state.appliances].sort((a, b) => b.units - a.units).slice(0, 4);
      const totalUnits = state.totalUnits > 0 ? state.totalUnits : 1;

      sorted.forEach((a) => {
        const pct = Math.min(100, Math.round((a.units / totalUnits) * 100));
        topBox.append(
          h("div", { class: "appliance-bar-item" },
            h("div", { class: "app-meta-line" },
              h("div", { class: "app-name-wrap" },
                h("span", {}, a.name),
                h("span", { class: "app-watts-pill" }, `(${num(a.watts)} W × ${a.quantity})`)
              ),
              h("div", { class: "app-val-wrap" }, `${units(a.units)} kWh (${pct}%)`)
            ),
            h("div", { class: "app-progress-track" },
              h("div", { class: "app-progress-fill", style: `width: ${pct}%;` })
            )
          )
        );
      });
    }
  }

  // 3. ToD Status Snapshot
  const todBox = $("overviewTodSnapshot");
  if (todBox) {
    todBox.replaceChildren();
    const peakPct = 20;
    const offPeakPct = 15;
    todBox.append(
      h("div", { class: "tod-mini-bar" },
        h("div", { style: "flex: 6; background: var(--saving);", title: "Off-Peak (00:00 - 06:00)" }),
        h("div", { style: "flex: 12; background: var(--primary);", title: "Normal (06:00 - 18:00)" }),
        h("div", { style: "flex: 4; background: var(--meter-red);", title: "Peak (18:00 - 22:00)" }),
        h("div", { style: "flex: 2; background: var(--saving);", title: "Off-Peak (22:00 - 24:00)" })
      ),
      h("div", { class: "tod-status-card" },
        h("div", {},
          h("div", { style: "font-weight: 600; font-size: 0.92rem;" }, "⚡ Peak Hours: 18:00 – 22:00"),
          h("div", { style: "font-size: 0.8rem; color: var(--ink-soft); margin-top: 2px;" }, `Surcharge: +${peakPct}% | Night Rebate: -${offPeakPct}%`)
        ),
        h("span", { class: "tod-badge peak" }, "Peak Surcharge")
      ),
      h("div", { class: "tod-tip-badge" },
        "💡 Shift heavy loads (washing machines, water heaters) between 22:00 and 06:00 to save up to 15% on each shifted kWh."
      )
    );
  }

  // 4. Carbon & Environmental Footprint
  const carbonBox = $("overviewCarbonWidget");
  if (carbonBox) {
    carbonBox.replaceChildren();
    const c = state.carbon || { treesNeededAnnual: 0, carKmEquivalent: 0, phoneChargesEquivalent: 0, annualCo2Kg: 0 };
    carbonBox.append(
      h("div", { class: "mini-eco-card" },
        h("div", { class: "mini-eco-icon" }, "🌳"),
        h("div", {},
          h("div", { class: "mini-eco-val" }, String(c.treesNeededAnnual)),
          h("div", { class: "mini-eco-lbl" }, "Trees to offset/yr")
        )
      ),
      h("div", { class: "mini-eco-card" },
        h("div", { class: "mini-eco-icon" }, "🚗"),
        h("div", {},
          h("div", { class: "mini-eco-val" }, num(c.carKmEquivalent)),
          h("div", { class: "mini-eco-lbl" }, "Petrol car km/mo")
        )
      ),
      h("div", { class: "mini-eco-card" },
        h("div", { class: "mini-eco-icon" }, "📱"),
        h("div", {},
          h("div", { class: "mini-eco-val" }, num(c.phoneChargesEquivalent)),
          h("div", { class: "mini-eco-lbl" }, "Phone charges")
        )
      ),
      h("div", { class: "mini-eco-card" },
        h("div", { class: "mini-eco-icon" }, "🌍"),
        h("div", {},
          h("div", { class: "mini-eco-val" }, `${num(c.annualCo2Kg)} kg`),
          h("div", { class: "mini-eco-lbl" }, "Annual CO₂")
        )
      )
    );
  }

  // 5. Recent History
  const histBox = $("overviewRecentHistory");
  if (histBox) {
    histBox.replaceChildren();
    const logs = state.history || [];
    if (logs.length === 0) {
      histBox.append(
        h("p", { style: "margin: 0; color: var(--ink-soft); font-size: 0.84rem;" },
          "No saved bill records yet. Record this month's bill in the Bill History tab."
        )
      );
    } else {
      const recent = logs.slice(0, 3);
      histBox.append(
        h("div", { style: "display: flex; flex-direction: column; gap: 0.4rem;" },
          ...recent.map(l =>
            h("div", { style: "display: flex; justify-content: space-between; align-items: center; padding: 0.25rem 0;" },
              h("span", { style: "font-weight: 600;" }, l.month),
              h("span", { style: "color: var(--ink-soft);" }, `${units(l.units)} kWh`),
              h("span", { style: "font-weight: 700; color: var(--primary);" }, inr(l.bill))
            )
          )
        )
      );
    }
  }
}

function renderAppliances() {
  const box = $("applianceList");

  box.replaceChildren();

  if (state.appliances.length === 0) {
    box.append(
      h(
        "p",
        { class: "empty" },
        "No appliances yet. Add one above, or load a sample household to see how the calculator works."
      ),
      h(
        "button",
        {
          class: "btn btn-primary",
          type: "button",
          onclick: () => run(loadSample)
        },
        "Load sample household"
      )
    );

    return;
  }

  const rows = state.appliances.map((a) =>
    h(
      "tr",
      {},
      h("td", {}, a.name),
      h("td", { class: "num" }, num(a.watts)),
      h("td", { class: "num" }, num(a.hours)),
      h("td", { class: "num" }, a.quantity),
      h("td", { class: "num" }, units(a.units)),
      h(
        "td",
        { class: "act" },
        h(
          "button",
          {
            class: "link-danger",
            type: "button",
            "aria-label": "Remove " + a.name,
            onclick: () => run(() => removeAppliance(a.id, a.index))
          },
          "Remove"
        )
      )
    )
  );

  box.append(
    h(
      "div",
      { class: "table-wrap" },
      h(
        "table",
        { class: "ledger" },
        h(
          "thead",
          {},
          h(
            "tr",
            {},
            h("th", {}, "Appliance"),
            h("th", { class: "num" }, "Watts"),
            h("th", { class: "num" }, "Hours/day"),
            h("th", { class: "num" }, "Qty"),
            h("th", { class: "num" }, "Units/month"),
            h("th", {}, "")
          )
        ),
        h("tbody", {}, ...rows)
      )
    ),
    h(
      "button",
      {
        class: "btn btn-quiet",
        type: "button",
        onclick: () => run(clearAll)
      },
      "Remove all"
    )
  );
}

function renderBreakdown() {
  const box = $("breakdownBody");

  box.replaceChildren();

  if (state.appliances.length === 0) {
    box.append(h("h2", {}, "Where the units go"), emptyNote());
    return;
  }

  const sorted = [...state.appliances].sort((a, b) => b.units - a.units);
  const bars = h("div", { class: "bars" });

  for (const a of sorted) {
    bars.append(
      h(
        "div",
        { class: "bar-row" },
        h("div", {}, label(a)),
        h(
          "div",
          { class: "bar-track" },
          h("div", {
            class: "bar-fill",
            style: `width:${a.share}%`
          })
        ),
        h(
          "div",
          { class: "bar-figure" },
          `${units(a.units)} units, ${a.share.toFixed(1)}%`
        )
      )
    );
  }

  box.append(
    h("h2", {}, "Where the units go"),
    bars,
    h("h2", {}, "How the bill adds up"),
    slabTable()
  );
}

function slabName(slab) {
  return slab.to === null
    ? `Above ${num(slab.from)} units`
    : `${num(slab.from)} to ${num(slab.to)} units`;
}

function slabTable() {
  let remaining = state.totalUnits;
  const rows = [];

  for (const slab of state.tariff.slabs) {
    const size = slab.to === null ? Infinity : slab.to - slab.from;
    const used = Math.max(0, Math.min(remaining, size));

    remaining -= used;

    if (used > 0) {
      rows.push(
        h(
          "tr",
          {},
          h("td", {}, slabName(slab)),
          h("td", { class: "num" }, units(used)),
          h("td", { class: "num" }, inr(slab.rate)),
          h("td", { class: "num" }, inr(used * slab.rate))
        )
      );
    }
  }

  if (state.tariff.fixedCharge > 0) {
    rows.push(
      h(
        "tr",
        {},
        h("td", { colspan: "3" }, "Fixed charge"),
        h("td", { class: "num" }, inr(state.tariff.fixedCharge))
      )
    );
  }

  return h(
    "div",
    { class: "table-wrap" },
    h(
      "table",
      { class: "ledger" },
      h(
        "thead",
        {},
        h(
          "tr",
          {},
          h("th", {}, "Slab"),
          h("th", { class: "num" }, "Your units"),
          h("th", { class: "num" }, "Rate per unit"),
          h("th", { class: "num" }, "Amount")
        )
      ),
      h("tbody", {}, ...rows),
      h(
        "tfoot",
        {},
        h(
          "tr",
          {},
          h("td", { colspan: "3" }, "Estimated bill"),
          h("td", { class: "num" }, inr(state.totalBill))
        )
      )
    )
  );
}

function renderSavings() {
  const box = $("savingsBody");

  box.replaceChildren();

  if (state.appliances.length === 0) {
    box.append(emptyNote());
    return;
  }

  if (state.suggestions.length === 0) {
    box.append(
      h(
        "p",
        { class: "empty" },
        "No suggestions right now. Your usage already looks efficient."
      )
    );
    return;
  }

  box.append(
    h(
      "p",
      { class: "hint" },
      "Ranked by monthly saving. Each saving is measured on its own, so don't add them up."
    )
  );

  for (const s of state.suggestions) {
    box.append(
      h(
        "div",
        { class: "save-row" },
        h(
          "div",
          { class: "save-text" },
          h("div", {}, s.text),
          h("div", { class: "save-units" }, `Saves ${units(s.units)} units a month`)
        ),
        h(
          "div",
          { class: "save-money" },
          h("div", { class: "save-month" }, inr(s.perMonth) + " a month"),
          h("div", { class: "save-year" }, inr(s.perYear) + " a year")
        )
      )
    );
  }
}

/* ---------- what-if ---------- */

function renderWhatIf() {
  const has = state.appliances.length > 0;

  $("whatifForm").hidden = !has;

  $("whatifEmpty").replaceChildren(
    ...(has ? [] : [emptyNote()])
  );

  if (!has) {
    $("whatifResult").replaceChildren();
    return;
  }

  const select = $("whatifAppliance");
  const previous = select.value;

  select.replaceChildren(
    ...state.appliances.map((a) =>
      h("option", { value: String(a.index) }, label(a))
    )
  );

  if (previous !== "" && state.appliances[Number(previous)]) {
    select.value = previous;
  }

  fillWhatIfInputs();
  renderWhatIfResult();
}

function fillWhatIfInputs() {
  const a = state.appliances[Number($("whatifAppliance").value)];

  if (a) {
    $("whatifHours").value = a.hours;
    $("whatifQty").value = a.quantity;
  }
}

function renderWhatIfResult() {
  const box = $("whatifResult");

  box.replaceChildren();

  if (!whatIfResult) return;

  const r = whatIfResult;
  const saves = r.savingMonth >= 0;
  const cls = saves ? "saving" : "extra";

  box.append(
    h(
      "h3",
      {},
      `${r.name} for ${num(r.hours)} hours a day, quantity ${r.quantity}`
    ),
    h(
      "div",
      { class: "table-wrap" },
      h(
        "table",
        { class: "ledger" },
        h(
          "thead",
          {},
          h(
            "tr",
            {},
            h("th", {}, ""),
            h("th", { class: "num" }, "Now"),
            h("th", { class: "num" }, "After the change")
          )
        ),
        h(
          "tbody",
          {},
          h(
            "tr",
            {},
            h("td", {}, "Units per month"),
            h("td", { class: "num" }, units(r.oldUnits)),
            h("td", { class: "num" }, units(r.newUnits))
          ),
          h(
            "tr",
            {},
            h("td", {}, "Bill"),
            h("td", { class: "num" }, inr(r.oldBill)),
            h("td", { class: "num" }, inr(r.newBill))
          )
        ),
        h(
          "tfoot",
          {},
          h(
            "tr",
            {},
            h("td", {}, saves ? "You save per month" : "You pay extra per month"),
            h("td", {}, ""),
            h("td", { class: "num " + cls }, inr(Math.abs(r.savingMonth)))
          ),
          h(
            "tr",
            {},
            h("td", {}, saves ? "You save per year" : "You pay extra per year"),
            h("td", {}, ""),
            h("td", { class: "num " + cls }, inr(Math.abs(r.savingYear)))
          )
        )
      )
    )
  );
}

/* ---------- tariff editor ---------- */

function loadDraftFromTariff() {
  const slabs = state.tariff.slabs;

  draftSlabs = slabs.map((s) => ({
    limit: s.to === null ? "" : String(s.to),
    rate: String(s.rate)
  }));

  $("fixedCharge").value = state.tariff.fixedCharge;
}

function renderSlabRows() {
  const box = $("slabRows");

  box.replaceChildren();

  draftSlabs.forEach((slab, i) => {
    const last = i === draftSlabs.length - 1;

    const limitInput = h("input", {
      type: "number",
      min: "0.1",
      step: "any",
      value: slab.limit,
      oninput: (e) => (draftSlabs[i].limit = e.target.value)
    });

    const rateInput = h("input", {
      type: "number",
      min: "0",
      step: "any",
      value: slab.rate,
      oninput: (e) => (draftSlabs[i].rate = e.target.value)
    });

    box.append(
      h(
        "div",
        { class: "slab-row" },
        h("div", { class: "slab-name" }, `Slab ${i + 1}`),
        last
          ? h(
              "label",
              {},
              "Units",
              h("input", {
                type: "text",
                value: "No upper limit",
                disabled: ""
              })
            )
          : h("label", {}, "Up to (units)", limitInput),
        h("label", {}, "Rate (₹ per unit)", rateInput),
        !last && draftSlabs.length > 1
          ? h(
              "button",
              {
                class: "link-danger",
                type: "button",
                "aria-label": `Remove slab ${i + 1}`,
                onclick: () => removeSlab(i)
              },
              "Remove"
            )
          : null
      )
    );
  });

  $("addSlab").disabled = draftSlabs.length >= 8;
}

function removeSlab(i) {
  draftSlabs.splice(i, 1);
  renderSlabRows();
}

/* ---------- seasonal consumption estimator ---------- */

function seasonName(season) {
  const names = {
    SUMMER: "Summer",
    WINTER: "Winter",
    RAINY: "Rainy"
  };

  return names[season] || season;
}

function renderSeasonalAvailability() {
  const has = state.appliances.length > 0;

  $("seasonalForm").hidden = !has;
  $("seasonalEmpty").hidden = has;

  if (!has) {
    $("seasonalResult").replaceChildren();
    $("seasonalComparison").replaceChildren();
  }
}

function renderSeasonalResult() {
  const box = $("seasonalResult");
  const comparisonBox = $("seasonalComparison");

  box.replaceChildren();
  comparisonBox.replaceChildren();

  if (!seasonalResult) return;

  const r = seasonalResult;

  // Summary cards
  const summary = h(
    "div",
    { class: "seasonal-summary" },
    h(
      "div",
      { class: "seasonal-card" },
      h("div", { class: "seasonal-label" }, "Daily consumption"),
      h("div", { class: "seasonal-value" }, units(r.dailyUnits) + " units"),
      h("div", { class: "seasonal-detail" }, "Estimated units per day")
    ),
    h(
      "div",
      { class: "seasonal-card" },
      h("div", { class: "seasonal-label" }, "Monthly consumption"),
      h("div", { class: "seasonal-value" }, units(r.monthlyUnits) + " units"),
      h("div", { class: "seasonal-detail" }, "Estimated units in 30 days")
    ),
    h(
      "div",
      { class: "seasonal-card" },
      h("div", { class: "seasonal-label" }, "Estimated monthly bill"),
      h("div", { class: "seasonal-value" }, inr(r.monthlyBill)),
      h("div", { class: "seasonal-detail" }, "Using your current slab tariff")
    )
  );

  // Appliance-wise consumption
  const applianceRows = r.appliances.map((a) =>
    h(
      "tr",
      {},
      h("td", {}, a.name),
      h("td", { class: "num" }, num(a.hours)),
      h("td", { class: "num" }, units(a.dailyUnits)),
      h("td", { class: "num" }, units(a.monthlyUnits))
    )
  );

  const applianceTable = h(
    "div",
    { class: "table-wrap" },
    h(
      "table",
      { class: "ledger" },
      h(
        "thead",
        {},
        h(
          "tr",
          {},
          h("th", {}, "Appliance"),
          h("th", { class: "num" }, "Seasonal hours/day"),
          h("th", { class: "num" }, "Daily units"),
          h("th", { class: "num" }, "Monthly units")
        )
      ),
      h("tbody", {}, ...applianceRows)
    )
  );

  box.append(
    h("h3", {}, seasonName(r.season) + " consumption report"),
    summary,
    h("h3", { class: "seasonal-section-title" }, "Appliance-wise consumption"),
    applianceTable
  );

  // Compare all three seasons
  const comparisonRows = r.comparison.map((item) => {
    const selected = item.season === r.season;

    return h(
      "tr",
      { class: selected ? "seasonal-selected" : "" },
      h("td", {}, seasonName(item.season) + (selected ? " (Selected)" : "")),
      h("td", { class: "num" }, units(item.dailyUnits)),
      h("td", { class: "num" }, units(item.monthlyUnits)),
      h("td", { class: "num" }, inr(item.monthlyBill))
    );
  });

  comparisonBox.append(
    h("h3", { class: "seasonal-section-title" }, "Comparison across all seasons"),
    h(
      "div",
      { class: "table-wrap" },
      h(
        "table",
        { class: "ledger seasonal-comparison" },
        h(
          "thead",
          {},
          h(
            "tr",
            {},
            h("th", {}, "Season"),
            h("th", { class: "num" }, "Daily units"),
            h("th", { class: "num" }, "Monthly units"),
            h("th", { class: "num" }, "Monthly bill")
          )
        ),
        h("tbody", {}, ...comparisonRows)
      )
    )
  );
}

async function calculateSeasonalConsumption() {
  if (state.appliances.length === 0) {
    toast("Add at least one appliance first.", true);
    return;
  }

  const season = $("seasonSelect").value;

  seasonalResult = await api("/api/seasonal", { season });

  renderSeasonalResult();

  toast(seasonName(season) + " consumption calculated");
}

/* ---------- Time of Day (ToD) ---------- */

function renderTodAvailability() {
  const has = state.appliances.length > 0;

  $("todEmpty").replaceChildren(emptyNote());
  $("todForm").hidden = !has;
  $("todEmpty").hidden = has;

  if (!has) {
    $("todResult").replaceChildren();
    $("todShiftSection").replaceChildren();
    $("todApplianceBreakdown").replaceChildren();
  }
}

async function calculateTod() {
  if (state.appliances.length === 0) {
    toast("Add at least one appliance first.", true);
    return;
  }

  const peakSurcharge = $("todPeakPct").value;
  const offPeakRebate = $("todOffPeakPct").value;

  todResult = await api("/api/tod", { peakSurcharge, offPeakRebate });
  renderTodResult();
  toast("Time of Day (ToD) tariff calculated");
}

function renderTodResult() {
  const resultBox = $("todResult");
  const shiftBox = $("todShiftSection");
  const appBox = $("todApplianceBreakdown");

  resultBox.replaceChildren();
  shiftBox.replaceChildren();
  appBox.replaceChildren();

  if (!todResult) return;
  const r = todResult;

  // 1. Summary Cards
  const netDiffText = r.netDifference > 0
    ? `+${inr(r.netDifference)} (Extra peak cost)`
    : r.netDifference < 0
    ? `${inr(Math.abs(r.netDifference))} (Saved under ToD!)`
    : `₹0.00 (Neutral)`;

  const netDiffColor = r.netDifference > 0 ? "var(--meter-red)" : "var(--saving)";

  const cards = h(
    "div",
    { class: "tod-card-grid" },
    h(
      "div",
      { class: "tod-card peak-border" },
      h("div", { class: "tod-label" }, "⚡ Peak Hours (18:00 - 22:00)"),
      h("div", { class: "tod-value", style: "color: var(--meter-red);" }, units(r.peakUnits) + " kWh"),
      h("div", { class: "tod-detail" }, `${units(r.peakShare)}% of total • Surcharge: +${inr(r.peakSurchargeAmount)} (+${r.peakSurchargePct}%)`)
    ),
    h(
      "div",
      { class: "tod-card normal-border" },
      h("div", { class: "tod-label" }, "☀️ Normal Hours (06:00 - 18:00)"),
      h("div", { class: "tod-value", style: "color: var(--steel);" }, units(r.normalUnits) + " kWh"),
      h("div", { class: "tod-detail" }, `${units(r.normalShare)}% of total • Standard slab rate`)
    ),
    h(
      "div",
      { class: "tod-card offpeak-border" },
      h("div", { class: "tod-label" }, "🌙 Off-Peak Hours (22:00 - 06:00)"),
      h("div", { class: "tod-value", style: "color: var(--saving);" }, units(r.offPeakUnits) + " kWh"),
      h("div", { class: "tod-detail" }, `${units(r.offPeakShare)}% of total • Discount: -${inr(r.offPeakDiscountAmount)} (-${r.offPeakRebatePct}%)`)
    ),
    h(
      "div",
      { class: "tod-card bill-border" },
      h("div", { class: "tod-label" }, "💰 Simulated ToD Monthly Bill"),
      h("div", { class: "tod-value" }, inr(r.todBill)),
      h("div", { class: "tod-detail" }, `Standard bill: ${inr(r.standardBill)} • Impact: `, h("span", { style: `color: ${netDiffColor}; font-weight: 600;` }, netDiffText))
    )
  );

  resultBox.append(
    h("h3", {}, "Time of Day (ToD) Consumption & Bill Analysis"),
    cards
  );

  // 2. Smart Shift Opportunities
  if (r.shiftOpportunities && r.shiftOpportunities.length > 0) {
    const shiftCards = r.shiftOpportunities.map((s) =>
      h(
        "div",
        { class: "shift-card" },
        h(
          "div",
          { class: "shift-info" },
          h("div", { class: "shift-title" }, `Shift ${s.name} to Off-Peak Hours`),
          h("div", { class: "shift-tip" }, s.recommendation),
          h("div", { class: "tod-detail", style: "margin-top: 0.2rem;" }, `Shifts ${units(s.unitsShifted)} units/month away from peak surcharge`)
        ),
        h(
          "div",
          { class: "shift-savings" },
          h("div", { class: "shift-amount" }, `+${inr(s.monthlySavings)}/mo`),
          h("div", { class: "shift-year" }, `${inr(s.yearlySavings)} / year`)
        )
      )
    );

    shiftBox.append(
      h("h3", { class: "seasonal-section-title" }, `💡 Shift & Save Recommendations (Save up to ${inr(r.potentialShiftSavings)}/month)`),
      h("p", { class: "hint" }, "By running heavy or flexible appliances during off-peak night hours instead of peak evening hours, you avoid the peak surcharge and unlock off-peak discounts."),
      ...shiftCards
    );
  } else {
    shiftBox.append(
      h("h3", { class: "seasonal-section-title" }, "💡 Shift & Save Recommendations"),
      h("p", { class: "hint" }, "Great job! None of your heavy appliances are causing major peak-hour surcharges.")
    );
  }

  // 3. Appliance-wise ToD Breakdown Table
  const rows = r.appliances.map((a) =>
    h(
      "tr",
      {},
      h("td", {}, a.quantity > 1 ? `${a.name} (×${a.quantity})` : a.name),
      h("td", { class: "num" }, `${num(a.peakHours)}h (${units(a.peakUnits)})`),
      h("td", { class: "num" }, `${num(a.normalHours)}h (${units(a.normalUnits)})`),
      h("td", { class: "num" }, `${num(a.offPeakHours)}h (${units(a.offPeakUnits)})`),
      h("td", { class: "num", style: "font-weight: 600;" }, units(a.totalUnits))
    )
  );

  appBox.append(
    h("h3", { class: "seasonal-section-title" }, "Appliance-Wise Slot Breakdown"),
    h(
      "div",
      { class: "table-wrap" },
      h(
        "table",
        { class: "ledger" },
        h(
          "thead",
          {},
          h(
            "tr",
            {},
            h("th", {}, "Appliance"),
            h("th", { class: "num", style: "color: var(--meter-red);" }, "⚡ Peak (18-22h)"),
            h("th", { class: "num", style: "color: var(--steel);" }, "☀️ Normal (06-18h)"),
            h("th", { class: "num", style: "color: var(--saving);" }, "🌙 Off-Peak (22-06h)"),
            h("th", { class: "num" }, "Total units")
          )
        ),
        h("tbody", {}, ...rows)
      )
    )
  );
}

function renderCarbon() {
  const box = $("carbonContent");
  if (!box) return;
  box.replaceChildren();

  const c = state && state.carbon;
  if (!c) return;

  // Header pill update
  $("greenScorePill").textContent = `🌱 Score: ${c.greenScore} (${c.grade})`;

  if (state.appliances.length === 0) {
    box.append(emptyNote());
    return;
  }

  // 1. Hero Card
  const gradeClass = "grade-" + c.grade.replace("+", "-plus");
  const hero = h(
    "div",
    { class: "carbon-hero" },
    h(
      "div",
      { class: "grade-badge-wrap" },
      h("div", { class: `grade-circle ${gradeClass}` }, c.grade),
      h("div", { class: "grade-score-num" }, `${c.greenScore} / 100`)
    ),
    h(
      "div",
      { class: "carbon-hero-info" },
      h("div", { class: "carbon-hero-title" }, c.ratingTitle),
      h("div", { class: "carbon-hero-desc" }, c.ratingDescription),
      h(
        "div",
        { class: "carbon-meter-track" },
        h("div", { class: "carbon-meter-fill", style: `width: ${c.greenScore}%;` })
      )
    )
  );

  // 2. Equivalents Grid
  const grid = h(
    "div",
    { class: "carbon-equiv-grid" },
    h(
      "div",
      { class: "carbon-card" },
      h("div", { class: "carbon-card-icon" }, "💨"),
      h("div", { class: "carbon-card-val" }, `${units(c.monthlyCo2Kg)} kg`),
      h("div", { class: "carbon-card-label" }, `Monthly CO₂ footprint (${units(c.annualCo2Tonnes)} metric tonnes/yr)`)
    ),
    h(
      "div",
      { class: "carbon-card" },
      h("div", { class: "carbon-card-icon" }, "🌳"),
      h("div", { class: "carbon-card-val" }, `${c.treesNeededAnnual} trees`),
      h("div", { class: "carbon-card-label" }, "Mature trees needed to offset your annual power usage")
    ),
    h(
      "div",
      { class: "carbon-card" },
      h("div", { class: "carbon-card-icon" }, "🚗"),
      h("div", { class: "carbon-card-val" }, `${Math.round(c.carKmEquivalent).toLocaleString()} km`),
      h("div", { class: "carbon-card-label" }, "Driving equivalent in an average petrol car this month")
    ),
    h(
      "div",
      { class: "carbon-card" },
      h("div", { class: "carbon-card-icon" }, "📱"),
      h("div", { class: "carbon-card-val" }, `${c.phoneChargesEquivalent.toLocaleString()}`),
      h("div", { class: "carbon-card-label" }, "Equivalent smartphone full battery charges")
    )
  );

  box.append(hero, grid);

  // 3. Potential Eco-Savings Banner
  if (c.potentialCo2SavedKgMonth > 0.1) {
    box.append(
      h(
        "div",
        { class: "carbon-eco-banner" },
        h("div", { style: "font-size: 1.8rem;" }, "🌿"),
        h(
          "div",
          {},
          h("h4", {}, `Eco-Savings Potential: Save ${units(c.potentialCo2SavedKgMonth)} kg CO₂ per month!`),
          h(
            "p",
            {},
            `By following the efficiency tips in your Savings tab, your household will prevent ${units(c.potentialCo2SavedKgYear)} kg of carbon emissions annually — the environmental equivalent of planting ${c.potentialTreesSaved} trees every single year.`
          )
        )
      )
    );
  }

  // 4. Appliance Carbon Table
  if (c.applianceShares && c.applianceShares.length > 0) {
    const rows = c.applianceShares.map((a) =>
      h(
        "tr",
        {},
        h("td", {}, a.name),
        h("td", { class: "num" }, units(a.monthlyKwh) + " kWh"),
        h("td", { class: "num", style: "font-weight: 600;" }, units(a.monthlyCo2Kg) + " kg"),
        h("td", { class: "num" }, units(a.carbonSharePct) + "%")
      )
    );

    box.append(
      h("h3", { class: "seasonal-section-title" }, "Appliance-Wise Carbon Footprint Breakdown"),
      h(
        "div",
        { class: "table-wrap" },
        h(
          "table",
          { class: "ledger" },
          h(
            "thead",
            {},
            h(
              "tr",
              {},
              h("th", {}, "Appliance"),
              h("th", { class: "num" }, "Monthly kWh"),
              h("th", { class: "num" }, "CO₂ Emissions"),
              h("th", { class: "num" }, "Carbon Share")
            )
          ),
          h("tbody", {}, ...rows)
        )
      )
    );
  }
}

function renderHistory() {
  const box = $("historyTable");
  if (!box) return;
  box.replaceChildren();

  const logs = state && state.history ? state.history : [];
  if (logs.length === 0) {
    box.append(
      h("p", { class: "empty" }, "No monthly bill records saved in the database yet. Use the form above to log this month's bill snapshot.")
    );
    return;
  }

  box.append(renderHistoryChart(logs));

  const rows = logs.map((log) =>
    h(
      "tr",
      {},
      h("td", { style: "font-weight: 600;" }, log.month),
      h("td", { class: "num" }, units(log.units) + " kWh"),
      h("td", { class: "num", style: "font-weight: 600; color: var(--steel);" }, inr(log.bill)),
      h("td", { class: "num", style: "color: var(--ink-soft); font-size: 0.85rem;" }, log.date)
    )
  );

  box.append(
    h(
      "div",
      { class: "table-wrap" },
      h(
        "table",
        { class: "ledger" },
        h(
          "thead",
          {},
          h(
            "tr",
            {},
            h("th", {}, "Month / Period"),
            h("th", { class: "num" }, "Units (kWh)"),
            h("th", { class: "num" }, "Bill Amount"),
            h("th", { class: "num" }, "Logged On")
          )
        ),
        h("tbody", {}, ...rows)
      )
    )
  );
}

/* ---------- email alerts ---------- */

let alertsFormUser = null;

function renderAlerts() {
  const a = state.alerts || { email: null, budget: 0, alertSentThisMonth: false, mailConfigured: false };

  // Fill the form once per account, so a re-render never wipes what the user is typing
  if (alertsFormUser !== state.user.username) {
    alertsFormUser = state.user.username;
    $("alertBudget").value = a.budget > 0 ? a.budget : "";
  }

  $("alertEmailDisplay").textContent = a.email || "No email on this account";
  $("alertEmailDisplay").classList.toggle("missing", !a.email);

  const note = $("alertsSetupNote");
  note.replaceChildren();
  if (!a.mailConfigured) {
    note.append(
      h("div", { class: "alerts-note" },
        h("strong", {}, "Email sending isn't set up on this server yet. "),
        "Your settings will still be saved. To turn sending on, copy ",
        h("code", {}, "mail.properties.example"),
        " to ",
        h("code", {}, "mail.properties"),
        " in the project folder, add a Gmail address and app password, and refresh this page."
      )
    );
  }

  // Budget meter
  const meter = $("budgetMeter");
  meter.replaceChildren();
  if (!(a.budget > 0)) {
    meter.append(h("p", { class: "empty" }, "No budget set. Enter a monthly budget to get an alert when your bill goes over it."));
  } else {
    const pct = (state.totalBill / a.budget) * 100;
    const over = state.totalBill > a.budget;
    const tone = over ? "over" : pct >= 80 ? "near" : "ok";
    const statusText = over
      ? `Over budget by ${inr(state.totalBill - a.budget)}`
      : `${inr(a.budget - state.totalBill)} left before your budget`;

    meter.append(
      h("div", { class: "budget-figures" },
        h("span", { class: "budget-bill" }, inr(state.totalBill)),
        h("span", { class: "budget-of" }, ` of ${inr(a.budget)}`)
      ),
      h("div", { class: "budget-track", role: "progressbar", "aria-valuemin": "0", "aria-valuemax": "100", "aria-valuenow": String(Math.round(Math.min(pct, 100))) },
        h("div", { class: `budget-fill ${tone}`, style: `width: ${Math.min(pct, 100)}%;` })
      ),
      h("div", { class: `budget-status ${tone}` },
        (over ? "▲ " : pct >= 80 ? "● " : "✓ ") + statusText + ` (${pct.toFixed(0)}%)`
      ),
      h("p", { class: "budget-alert-line" },
        !a.email
          ? "This account has no email address, so no alert can be sent. Create an account with your email."
          : a.alertSentThisMonth
            ? `✉ Alert already sent to ${a.email} this month.`
            : over && !a.mailConfigured
              ? "An alert would be sent now, but email sending isn't set up."
              : `You'll get one email at ${a.email} if the bill goes over.`
      )
    );
  }

  $("emailReportDesc").textContent = !a.email
    ? "This account has no email address. Create an account with your email to use this."
    : !(a.budget > 0)
      ? "Set and save your monthly limit first."
      : `Email the alert message with a short bill summary to ${a.email}.`;
  $("emailReportBtn").disabled = !a.email || !a.mailConfigured || !(a.budget > 0);
}

async function saveAlerts() {
  const budget = $("alertBudget").value.trim();
  const newState = await api("/api/alerts/settings", { budget });
  alertsFormUser = null; // refill from what the server saved
  setState(newState);
  if (!newState.notice) toast("Alert settings saved.");
}

async function emailReport() {
  const btn = $("emailReportBtn");
  btn.disabled = true;
  btn.textContent = "Sending…";
  try {
    const res = await api("/api/alerts/send", {});
    toast(res.over
      ? `Alert emailed to ${res.sentTo}: your bill has crossed your limit.`
      : `Email sent to ${res.sentTo}: your bill is within your limit.`);
    setState(await api("/api/state"));
  } finally {
    btn.textContent = "✉ Send alert email";
    renderAlerts();
  }
}

/* ---------- delete account ---------- */

function openDeleteAccount() {
  $("deleteWho").textContent = state.user.username;
  $("deleteForm").reset();
  $("deleteModal").showModal();
  $("deletePassword").focus();
}

async function deleteAccount() {
  const password = $("deletePassword").value;
  const who = state.user.username;
  await api("/api/auth/delete", { password });
  $("deleteModal").close();
  clearSession();
  requireLogin();
  toast(`Account ${who} and all its data were deleted.`);
}

/* ---------- bill history trend chart ---------- */

let historyMetric = "bill";

// Pick a round tick step (1, 2, 2.5 or 5 x 10^n) giving about 4 gridlines,
// then end the axis at the first tick at or above the largest value.
function niceAxis(maxValue) {
  if (!(maxValue > 0)) return { max: 1, step: 0.25 };
  const raw = maxValue / 4;
  const power = Math.pow(10, Math.floor(Math.log10(raw)));
  const n = raw / power;
  const step = (n < 1.5 ? 1 : n < 2.25 ? 2 : n < 3.5 ? 2.5 : n < 7.5 ? 5 : 10) * power;
  return { max: Math.ceil(maxValue / step) * step, step };
}

function renderHistoryChart(logs) {
  // Server sends newest first; the chart reads left (oldest) to right (newest)
  const data = [...logs].reverse();
  const isBill = historyMetric === "bill";
  const value = (d) => (isBill ? d.bill : d.units);
  const fmt = (n) => (isBill ? inr(n) : units(n) + " kWh");
  const fmtAxis = (n) =>
    (isBill ? "₹" : "") + Number(n).toLocaleString("en-IN", { maximumFractionDigits: 1 });

  const axis = niceAxis(Math.max(...data.map(value)));
  const max = axis.max;
  const ticks = [];
  for (let t = 0; t <= max + axis.step / 2; t += axis.step) ticks.push(t);

  // Summary stats
  const latest = data[data.length - 1];
  const previous = data.length > 1 ? data[data.length - 2] : null;
  const avg = data.reduce((s, d) => s + value(d), 0) / data.length;
  const peak = data.reduce((a, b) => (value(b) > value(a) ? b : a));

  let changeNode;
  if (previous && value(previous) > 0) {
    const pct = ((value(latest) - value(previous)) / value(previous)) * 100;
    const up = pct > 0.05;
    const down = pct < -0.05;
    changeNode = h(
      "span",
      { class: "hc-change " + (up ? "up" : down ? "down" : "flat") },
      (up ? "▲ " : down ? "▼ " : "■ ") + Math.abs(pct).toFixed(1) + "%"
    );
  }

  const stat = (lbl, val, meta) =>
    h(
      "div",
      { class: "hc-stat" },
      h("span", { class: "hc-stat-label" }, lbl),
      h("span", { class: "hc-stat-value" }, val),
      h("span", { class: "hc-stat-meta" }, ...meta)
    );

  const stats = h(
    "div",
    { class: "hc-stats" },
    stat("Latest", fmt(value(latest)), [
      latest.month,
      changeNode ? " · " : "",
      changeNode || "",
      changeNode ? " vs last" : ""
    ]),
    stat("Monthly average", fmt(avg), [`Across ${data.length} logged month${data.length > 1 ? "s" : ""}`]),
    stat("Highest", fmt(value(peak)), [peak.month])
  );

  // Metric toggle
  const toggleBtn = (key, text) =>
    h(
      "button",
      {
        type: "button",
        class: "hc-toggle-btn" + (historyMetric === key ? " active" : ""),
        "aria-pressed": String(historyMetric === key),
        onclick: () => {
          if (historyMetric === key) return;
          historyMetric = key;
          renderHistory();
        }
      },
      text
    );

  const head = h(
    "div",
    { class: "hc-head" },
    h(
      "div",
      {},
      h("h3", { class: "panel-title" }, isBill ? "Monthly bill trend" : "Monthly consumption trend"),
      h("p", { class: "panel-desc" }, `Last ${data.length} logged month${data.length > 1 ? "s" : ""}, oldest to newest`)
    ),
    h("div", { class: "hc-toggle", role: "group", "aria-label": "Chart metric" },
      toggleBtn("bill", "Bill (₹)"),
      toggleBtn("units", "Units (kWh)")
    )
  );

  // Plot: gridlines + bars
  const grid = h(
    "div",
    { class: "hc-grid", "aria-hidden": "true" },
    ...ticks.map((t) =>
      h(
        "div",
        { class: "hc-gridline" + (t === 0 ? " base" : ""), style: `bottom: ${(t / max) * 100}%;` },
        h("span", { class: "hc-tick" }, fmtAxis(t))
      )
    )
  );

  const tip = h("div", { class: "hc-tip", role: "status" });
  const plot = h("div", { class: "hc-plot" });

  const showTip = (col, d) => {
    tip.replaceChildren(
      h("div", { class: "hc-tip-title" }, d.month),
      h("div", { class: "hc-tip-row" }, h("span", {}, "Bill"), h("strong", {}, inr(d.bill))),
      h("div", { class: "hc-tip-row" }, h("span", {}, "Units"), h("strong", {}, units(d.units) + " kWh")),
      h("div", { class: "hc-tip-date" }, "Logged " + d.date)
    );
    tip.classList.add("show");
    const plotW = plot.clientWidth;
    const tipW = tip.offsetWidth;
    const center = col.offsetLeft + col.offsetWidth / 2;
    const left = Math.min(Math.max(center - tipW / 2, 0), plotW - tipW);
    tip.style.left = left + "px";
    bars.querySelectorAll(".hc-col").forEach((c) => c.classList.toggle("dim", c !== col));
  };

  const hideTip = () => {
    tip.classList.remove("show");
    bars.querySelectorAll(".hc-col").forEach((c) => c.classList.remove("dim"));
  };

  const bars = h(
    "div",
    { class: "hc-bars" },
    ...data.map((d, i) => {
      const pct = (value(d) / max) * 100;
      const isLatest = i === data.length - 1;
      const col = h(
        "div",
        {
          class: "hc-col" + (isLatest ? " latest" : ""),
          tabindex: "0",
          "aria-label": `${d.month}: bill ${inr(d.bill)}, ${units(d.units)} kWh`
        },
        h(
          "div",
          { class: "hc-bar", style: `height: ${pct}%;` },
          isLatest ? h("span", { class: "hc-bar-label" }, fmt(value(d))) : null
        )
      );
      col.addEventListener("mouseenter", () => showTip(col, d));
      col.addEventListener("focus", () => showTip(col, d));
      col.addEventListener("mouseleave", hideTip);
      col.addEventListener("blur", hideTip);
      return col;
    })
  );

  plot.append(grid, bars, tip);

  const xAxis = h(
    "div",
    { class: "hc-xaxis", "aria-hidden": "true" },
    ...data.map((d) => h("span", { class: "hc-xlabel", title: d.month }, d.month))
  );

  return h(
    "div",
    { class: "panel history-chart" },
    head,
    stats,
    h("div", { class: "hc-frame" }, plot, xAxis)
  );
}

/* ---------- actions ---------- */

async function removeAppliance(id, index) {
  const params = id !== undefined ? { id } : { index };
  setState(await api("/api/remove", params));
}

function switchAuthTab(tab) {
  const isLogin = tab === "login";
  $("tabLoginBtn").classList.toggle("active", isLogin);
  $("tabRegisterBtn").classList.toggle("active", !isLogin);
  $("loginForm").hidden = !isLogin;
  $("registerForm").hidden = isLogin;
  $("forgotForm").hidden = true;
}

/* ---------- show / hide password ---------- */

function setupPasswordToggles() {
  for (const input of document.querySelectorAll('input[type="password"]')) {
    const wrap = document.createElement("span");
    wrap.className = "pw-wrap";
    input.replaceWith(wrap);
    wrap.appendChild(input);

    const btn = document.createElement("button");
    btn.type = "button";
    btn.className = "pw-toggle";
    btn.textContent = "Show";
    btn.setAttribute("aria-label", "Show password");
    btn.setAttribute("aria-pressed", "false");
    btn.addEventListener("click", (e) => {
      e.preventDefault();
      const show = input.type === "password";
      input.type = show ? "text" : "password";
      btn.textContent = show ? "Hide" : "Show";
      btn.setAttribute("aria-label", show ? "Hide password" : "Show password");
      btn.setAttribute("aria-pressed", String(show));
      input.focus();
    });
    wrap.appendChild(btn);

    // Mask the password again when its form is submitted or reset
    const hide = () => {
      input.type = "password";
      btn.textContent = "Show";
      btn.setAttribute("aria-label", "Show password");
      btn.setAttribute("aria-pressed", "false");
    };
    input.form?.addEventListener("submit", hide);
    input.form?.addEventListener("reset", hide);
  }
}

/* ---------- forgot password ---------- */

let forgotStep = 1;
let resendTimer = null;

// Keep "Send a new code" disabled with a visible countdown until the server allows another code
function startResendCountdown(seconds) {
  const btn = $("forgotResend");
  clearInterval(resendTimer);
  let left = Math.max(0, Math.ceil(seconds));
  const tick = () => {
    if (left <= 0) {
      clearInterval(resendTimer);
      btn.disabled = false;
      btn.textContent = "Send a new code";
      return;
    }
    btn.disabled = true;
    btn.textContent = `Send a new code (${left}s)`;
    left--;
  };
  tick();
  resendTimer = setInterval(tick, 1000);
}

function showForgot() {
  forgotStep = 1;
  $("forgotForm").reset();
  $("forgotEmail").value = $("loginUsername").value.includes("@") ? $("loginUsername").value.trim() : "";
  $("forgotEmail").readOnly = false;
  $("forgotStep2").hidden = true;
  $("forgotResend").hidden = true;
  clearInterval(resendTimer);
  $("forgotSubmit").textContent = "Send code";
  $("forgotHint").textContent = "Enter the email you log in with. We'll email you a 6-digit code.";
  for (const id of ["forgotCode", "forgotNewPassword", "forgotConfirm"]) $(id).required = false;

  $("loginForm").hidden = true;
  $("registerForm").hidden = true;
  $("forgotForm").hidden = false;
  $("tabLoginBtn").classList.remove("active");
  $("tabRegisterBtn").classList.remove("active");
  $("forgotEmail").focus();
}

async function sendResetCode() {
  const email = $("forgotEmail").value.trim();
  const res = await api("/api/auth/forgot", { email });
  forgotStep = 2;
  $("forgotEmail").readOnly = true;
  $("forgotStep2").hidden = false;
  $("forgotResend").hidden = false;
  $("forgotSubmit").textContent = "Reset password";
  $("forgotHint").textContent = res.message;
  for (const id of ["forgotCode", "forgotNewPassword", "forgotConfirm"]) $(id).required = true;
  startResendCountdown(res.retryAfter || 60);
  if (res.sent === false) {
    toast(res.message, true);
  } else {
    $("forgotCode").value = "";
    toast("Code sent. The newest code is the one that works.");
  }
  $("forgotCode").focus();
}

async function submitNewPassword() {
  const email = $("forgotEmail").value.trim();
  const code = $("forgotCode").value.trim();
  const password = $("forgotNewPassword").value;
  if (password !== $("forgotConfirm").value) {
    throw new Error("The two new passwords don't match.");
  }
  await api("/api/auth/reset", { email, code, password });
  switchAuthTab("login");
  $("loginUsername").value = email;
  $("loginPassword").value = "";
  $("loginPassword").focus();
  toast("Password changed. Log in with your new password.");
}

/* ---------- login gate ---------- */

// Remember the session in localStorage (for API calls) and in a cookie
// (so plain links such as the report download also know who is logged in).
function saveSession(token, username) {
  authToken = token;
  localStorage.setItem("electricity_token", token);
  localStorage.setItem("electricity_user", username);
  document.cookie = `token=${token}; path=/; SameSite=Strict`;
}

function clearSession() {
  authToken = "";
  localStorage.removeItem("electricity_token");
  localStorage.removeItem("electricity_user");
  document.cookie = "token=; path=/; max-age=0; SameSite=Strict";
}

// Hide the dashboard and show the login box; it cannot be dismissed.
function requireLogin() {
  document.body.classList.add("auth-locked");
  $("closeAuthModal").hidden = true;
  switchAuthTab("login");
  $("loginForm").reset();
  $("registerForm").reset();
  const modal = $("authModal");
  if (!modal.open) modal.showModal();
  $("loginUsername").focus();
}

async function enterDashboard() {
  setState(await api("/api/state"));
  document.body.classList.remove("auth-locked");
  $("closeAuthModal").hidden = false;
  if ($("authModal").open) $("authModal").close();
  showView("overview");
}

// On every page load or refresh: end any previous session and ask for login again.
async function checkSession() {
  if (authToken) {
    try {
      await api("/api/auth/logout", { token: authToken });
    } catch (e) {
      // Ignore: the login screen is shown either way
    }
  }
  clearSession();
  requireLogin();
}

async function handleLogin(username, password) {
  const res = await api("/api/auth/login", { username, password });
  saveSession(res.token, res.user.username);
  await enterDashboard();
  toast(`Welcome back, ${res.user.fullName}!`);
}

async function handleRegister(username, password, fullName) {
  const res = await api("/api/auth/register", { username, password, fullName });
  saveSession(res.token, res.user.username);
  await enterDashboard();
  toast(`Account created! Welcome, ${res.user.fullName}!`);
}

async function handleLogout() {
  await api("/api/auth/logout", { token: authToken });
  clearSession();
  requireLogin();
  toast("You have been logged out.");
}

async function handleLogBill() {
  const monthYear = $("historyMonth").value.trim();
  setState(await api("/api/history/log", { monthYear }));
  $("historyMonth").value = "";
  toast(`Logged bill for ${monthYear} into database!`);
}

async function clearAll() {
  if (!window.confirm("Remove all appliances?")) return;

  setState(await api("/api/clear", {}));
}

async function loadSample() {
  let latest = null;

  for (const a of SAMPLE_HOUSEHOLD) {
    latest = await api("/api/add", a);
  }

  setState(latest);
  toast("Loaded a sample household");
}

const VIEW_TITLES = {
  overview: "Overview",
  appliances: "Appliances",
  breakdown: "Usage Breakdown",
  savings: "Ways to Save",
  whatif: "What-If Simulator",
  tariff: "Tariff Slabs",
  seasonal: "Seasonal Estimator",
  tod: "Time of Day (ToD)",
  carbon: "Green Score & CO₂",
  history: "Bill History",
  alerts: "Email Alerts"
};

function showView(name) {
  document.querySelectorAll(".view").forEach((v) => {
    v.hidden = v.id !== "view-" + name;
  });

  document.querySelectorAll("[data-view]").forEach((b) => {
    const on = b.dataset.view === name;

    b.classList.toggle("active", on);
    b.setAttribute("aria-current", on ? "page" : "false");
  });

  const titleEl = $("currentViewTitle");
  if (titleEl && VIEW_TITLES[name]) {
    titleEl.textContent = VIEW_TITLES[name];
  }

  const sidebar = $("sidebar");
  if (sidebar && sidebar.classList.contains("open")) {
    sidebar.classList.remove("open");
  }

  if (name === "overview") {
    renderOverview();
  }

  if (name === "tod" && !todResult && state && state.appliances.length > 0) {
    run(calculateTod);
  }
}

window.showView = showView;

/* ---------- wiring ---------- */

function setUp() {
  buildOdometer();

  document.querySelectorAll("[data-view]").forEach((b) => {
    b.addEventListener("click", () => showView(b.dataset.view));
  });

  const mobileBtn = $("mobileMenuBtn");
  if (mobileBtn) {
    mobileBtn.addEventListener("click", () => {
      const sb = $("sidebar");
      if (sb) sb.classList.toggle("open");
    });
  }

  // Common appliances
  const preset = $("preset");

  preset.append(
    h("option", { value: "" }, "Pick one, or type your own below")
  );

  PRESETS.forEach((p, i) => {
    preset.append(
      h("option", { value: String(i) }, `${p.name} (${p.watts} W)`)
    );
  });

  preset.addEventListener("change", () => {
    const p = PRESETS[Number(preset.value)];

    $("presetTip").textContent = p && p.tip ? p.tip : "";

    if (!p) return;

    $("name").value = p.name;
    $("watts").value = p.watts;
    $("hours").value = p.hours;
    $("hours").focus();
  });

  $("addForm").addEventListener("submit", (e) => {
    e.preventDefault();

    run(async () => {
      const name = $("name").value.trim();

      setState(
        await api("/api/add", {
          name,
          watts: $("watts").value,
          hours: $("hours").value,
          quantity: $("quantity").value
        })
      );

      toast("Added " + name);

      $("addForm").reset();
      $("presetTip").textContent = "";
      $("preset").focus();
    });
  });

  // What-if calculator
  $("whatifAppliance").addEventListener("change", fillWhatIfInputs);

  $("whatifForm").addEventListener("submit", (e) => {
    e.preventDefault();

    run(async () => {
      whatIfResult = await api("/api/whatif", {
        index: $("whatifAppliance").value,
        hours: $("whatifHours").value,
        quantity: $("whatifQty").value
      });

      renderWhatIfResult();
    });
  });

  // Tariff editor
  $("addSlab").addEventListener("click", () => {
    if (draftSlabs.length < 8) {
      draftSlabs.splice(
        draftSlabs.length - 1,
        0,
        { limit: "", rate: "" }
      );

      renderSlabRows();
    }
  });

  $("tariffForm").addEventListener("submit", (e) => {
    e.preventDefault();

    run(async () => {
      setState(
        await api("/api/tariff", {
          limits: draftSlabs.slice(0, -1).map((s) => s.limit).join(","),
          rates: draftSlabs.map((s) => s.rate).join(","),
          fixed: $("fixedCharge").value
        })
      );

      toast("Tariff saved");
    });
  });

  $("resetTariff").addEventListener("click", () =>
    run(async () => {
      setState(await api("/api/tariff/reset", {}));
      toast("Using the sample slabs");
    })
  );

  // Seasonal consumption estimator
  $("seasonalForm").addEventListener("submit", (e) => {
    e.preventDefault();

    run(calculateSeasonalConsumption);
  });

  // Time of Day (ToD) tariff estimator
  $("todForm").addEventListener("submit", (e) => {
    e.preventDefault();

    run(calculateTod);
  });

  // Auth modal & account handling
  $("authBtn").addEventListener("click", () => {
    $("authModal").showModal();
  });

  $("closeAuthModal").addEventListener("click", () => {
    if (document.body.classList.contains("auth-locked")) return;
    $("authModal").close();
  });

  // Block the Esc key from closing the login box while logged out
  $("authModal").addEventListener("cancel", (e) => {
    if (document.body.classList.contains("auth-locked")) e.preventDefault();
  });

  // Show / hide toggle on every password field
  setupPasswordToggles();

  // Forgot password
  $("forgotLink").addEventListener("click", showForgot);
  $("forgotBack").addEventListener("click", () => switchAuthTab("login"));
  $("forgotResend").addEventListener("click", () => run(sendResetCode));
  $("forgotForm").addEventListener("submit", (e) => {
    e.preventDefault();
    run(forgotStep === 1 ? sendResetCode : submitNewPassword);
  });

  $("tabLoginBtn").addEventListener("click", () => switchAuthTab("login"));
  $("tabRegisterBtn").addEventListener("click", () => switchAuthTab("register"));

  $("demoLoginBtn").addEventListener("click", () => {
    $("loginUsername").value = "demo";
    $("loginPassword").value = "demo123";
    $("loginForm").requestSubmit();
  });

  $("loginForm").addEventListener("submit", (e) => {
    e.preventDefault();
    run(() => handleLogin($("loginUsername").value, $("loginPassword").value));
  });

  $("registerForm").addEventListener("submit", (e) => {
    e.preventDefault();
    run(() => handleRegister($("regUsername").value, $("regPassword").value, $("regFullName").value));
  });

  $("logoutBtn").addEventListener("click", () => run(handleLogout));

  // Email alerts
  $("alertsForm").addEventListener("submit", (e) => {
    e.preventDefault();
    run(saveAlerts);
  });
  $("emailReportBtn").addEventListener("click", () => run(emailReport));

  // Delete account
  $("deleteAccountBtn").addEventListener("click", openDeleteAccount);
  $("cancelDelete").addEventListener("click", () => $("deleteModal").close());
  $("deleteForm").addEventListener("submit", (e) => {
    e.preventDefault();
    run(deleteAccount);
  });

  // Bill History logging
  $("historyForm").addEventListener("submit", (e) => {
    e.preventDefault();
    run(handleLogBill);
  });

  // Report download
  $("downloadBtn").addEventListener("click", (e) => {
    if (state && state.appliances.length === 0) {
      e.preventDefault();
      toast("Add an appliance before downloading the report.", true);
    }
  });

  // Default to overview dashboard
  showView("overview");

  // Ask for login first; load the dashboard only for a valid session
  run(checkSession);
}

setUp();
