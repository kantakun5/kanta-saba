import fs from "node:fs";
import path from "node:path";

const evidencePath = process.argv[2];
const harnessPath = process.argv[3];
if (!evidencePath || !harnessPath) {
  console.error("usage: node merge-harness.mjs <evidence.json> <harness.json>");
  process.exit(2);
}

const harness = JSON.parse(fs.readFileSync(harnessPath, "utf8"));
let doc;
if (fs.existsSync(evidencePath)) {
  doc = JSON.parse(fs.readFileSync(evidencePath, "utf8"));
} else {
  doc = {
    scenario: harness.scenario || "",
    pass: false,
    steps: [],
    notes: ["node did not write evidence"],
  };
}
doc.harness = harness;
if (!harness.keepServer) {
  if (
    !harness.propertiesByteMatch ||
    !harness.opsJsonMatch ||
    !harness.viaJarsRemoved ||
    harness.configByteMatch === false
  ) {
    doc.pass = false;
  }
}
fs.mkdirSync(path.dirname(evidencePath), { recursive: true });
fs.writeFileSync(evidencePath, `${JSON.stringify(doc, null, 2)}\n`, "utf8");
