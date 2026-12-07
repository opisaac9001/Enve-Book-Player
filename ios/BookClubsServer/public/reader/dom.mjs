// DOM helpers for the reader page. Text only ever goes in as text nodes.

export function node(tag, attributes = {}, ...children) {
  const element = document.createElement(tag);
  for (const [name, value] of Object.entries(attributes)) {
    if (value !== false && value != null) element.setAttribute(name, value === true ? "" : String(value));
  }
  for (const child of children.flat(Infinity)) {
    if (child != null && child !== false) element.append(child);
  }
  return element;
}

const status = () => document.querySelector("#status");
let statusTimer;

export function announce(message, error = false) {
  const element = status();
  clearTimeout(statusTimer);
  element.textContent = message;
  element.classList.toggle("error", error);
  element.hidden = false;
  if (!error) statusTimer = setTimeout(() => { element.hidden = true; }, 4200);
}

export async function perform(control, action) {
  if (control) control.disabled = true;
  try {
    await action();
  } catch (error) {
    announce(error.message, true);
  } finally {
    if (control) control.disabled = false;
  }
}

export function button(text, action, attributes = {}) {
  const control = node("button", { type: "button", ...attributes }, text);
  control.addEventListener("click", () => perform(control, action));
  return control;
}

let fieldCount = 0;

export function field(text, control) {
  const id = "reader-field-" + ++fieldCount;
  control.id = id;
  return node("label", { for: id, class: "field" }, node("span", {}, text), control);
}

export function select(text, options, selected, onChange, attributes = {}) {
  const control = node("select", attributes, options.map(([value, label]) =>
    node("option", { value, selected: String(value) === String(selected) }, label)));
  control.addEventListener("change", () => perform(null, () => onChange(control.value)));
  return field(text, control);
}

export function clock(seconds) {
  if (!Number.isFinite(seconds) || seconds < 0) return "–:––";
  const whole = Math.floor(seconds);
  const hours = Math.floor(whole / 3600);
  const minutes = Math.floor((whole % 3600) / 60);
  const rest = String(whole % 60).padStart(2, "0");
  return hours ? `${hours}:${String(minutes).padStart(2, "0")}:${rest}` : `${minutes}:${rest}`;
}

export const percent = (fraction) => Math.round(Math.min(1, Math.max(0, fraction)) * 100) + "%";
