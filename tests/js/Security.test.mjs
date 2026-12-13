import assert from "node:assert/strict";
import test from "node:test";
import client from "../../target/js-security-tests/index.cjs";

const { RPObject, marauroa } = client;

test("attribute assignment cannot replace an object's prototype", () => {
  const object = new RPObject();
  const originalPrototype = Object.getPrototypeOf(object);
  object.set("__proto__", { polluted: true });
  assert.equal(Object.getPrototypeOf(object), originalPrototype);
  assert.equal({}.polluted, undefined);
  object.set("name", "valid");
  assert.equal(object.name, "valid");
});

test("map entries cannot replace the map prototype", () => {
  const object = new RPObject();
  object.values = {};
  object.setMapEntry("values", "__proto__", { polluted: true });
  assert.equal(Object.getPrototypeOf(object.values), Object.prototype);
  assert.equal({}.polluted, undefined);
  object.setMapEntry("values", "name", "valid");
  assert.equal(object.values.name, "valid");
  object.unsetMapEntry("values", "name");
  assert.equal(object.values.name, undefined);
});

test("map roots cannot replace a class prototype", () => {
  class IsolatedRPObject extends RPObject {}
  const originalPrototype = IsolatedRPObject.prototype;
  const object = new IsolatedRPObject();
  try {
    object.setMapEntry("constructor", "prototype", { polluted: true });
    object.setMapEntry("prototype", "polluted", true);
    assert.equal(IsolatedRPObject.prototype, originalPrototype);
    assert.equal(object.name, undefined);
  } finally {
    delete RPObject.prototype.polluted;
  }
});

test("perception attributes cannot replace a plain object's prototype", () => {
  const object = {};
  marauroa.perceptionHandler.addChanges(object, {
    a: JSON.parse('{"__proto__":{"polluted":true},"name":"valid"}')
  });
  assert.equal(Object.getPrototypeOf(object), Object.prototype);
  assert.equal({}.polluted, undefined);
  assert.equal(object.name, "valid");
});

test("perception map roots cannot mutate class prototypes", () => {
  class IsolatedRPObject extends RPObject {}
  const originalPrototype = IsolatedRPObject.prototype;
  const object = new IsolatedRPObject();
  try {
    marauroa.perceptionHandler.addChanges(object, {
      m: {
        constructor: { a: { prototype: { polluted: true } } },
        "__proto__": { a: { unsafeInheritedMember: true } },
        values: { a: JSON.parse('{"__proto__":{"polluted":true},"name":"valid"}') }
      }
    });
    assert.equal(Object.getPrototypeOf(object), originalPrototype);
    assert.equal(IsolatedRPObject.prototype, originalPrototype);
    assert.equal(Object.getPrototypeOf(object.values), Object.prototype);
    assert.equal(object.values.name, "valid");
    assert.equal({}.polluted, undefined);
  } finally {
    delete RPObject.prototype.unsafeInheritedMember;
  }
});

