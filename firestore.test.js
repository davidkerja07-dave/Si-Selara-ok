const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ALICE_UID = "alice_kemenag_123";
const BOB_UID = "bob_other_456";

const [emulatorHost, emulatorPortStr] = (
  process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085"
).split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

function validBookingPayload(uid, overrides = {}) {
  const pastTime = new Date(Date.now() - 10000);
  return {
    userId: uid,
    namaPeminjam: "Drs. H. Mulyadi",
    tanggalPeminjaman: "2026-11-30",
    tanggalEpochMs: 1796000000000,
    durasiPinjam: "4 Jam",
    noWhatsapp: "081234567890",
    pilihanAula: "Aula PLHUT",
    catatan: "Rapat Manasik Haji",
    createdAt: pastTime,
    updatedAt: pastTime,
    ...overrides,
  };
}

before(async () => {
  const rules = fs.readFileSync("./firestore.rules", "utf8");
  testEnv = await initializeTestEnvironment({
    projectId: PROJECT_ID,
    firestore: {
      rules,
      host: emulatorHost,
      port: emulatorPort,
    },
  });
});

after(async () => {
  if (testEnv) {
    await testEnv.cleanup();
  }
});

beforeEach(async () => {
  if (testEnv) {
    await testEnv.clearFirestore();
  }
});

test("Unauthenticated user: cannot read or write bookings", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  await assertFails(
    unauthDb.collection("users").doc(ALICE_UID).collection("bookings").get()
  );
  await assertFails(
    unauthDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("bookings")
      .doc("booking_1")
      .set(validBookingPayload(ALICE_UID))
  );
});

test("Authenticated owner: valid create, list, partial update, conflict query, and delete succeed", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bookingsCol = aliceDb
    .collection("users")
    .doc(ALICE_UID)
    .collection("bookings");

  // Empty list query succeeds
  await assertSucceeds(bookingsCol.get());

  // Create booking without @DocumentId 'id' field
  await assertSucceeds(
    bookingsCol.doc("booking_1").set(validBookingPayload(ALICE_UID))
  );

  // Conflict check query matching Repository
  await assertSucceeds(
    bookingsCol
      .where("tanggalEpochMs", "==", 1796000000000)
      .where("pilihanAula", "==", "Aula PLHUT")
      .get()
  );

  // Partial update preserving createdAt and userId
  await assertSucceeds(
    bookingsCol.doc("booking_1").update({
      namaPeminjam: "H. Ahmad Fauzi",
      pilihanAula: "Aula Kemenag",
      catatan: "Acara Pembinaan",
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // Delete booking
  await assertSucceeds(bookingsCol.doc("booking_1").delete());
});

test("Authenticated user: cannot access or modify another user's bookings", async () => {
  await testEnv.withSecurityRulesDisabled(async (context) => {
    await context
      .firestore()
      .collection("users")
      .doc(BOB_UID)
      .collection("bookings")
      .doc("bob_booking_1")
      .set(validBookingPayload(BOB_UID));
  });

  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobBookingsCol = aliceDb
    .collection("users")
    .doc(BOB_UID)
    .collection("bookings");

  await assertFails(bobBookingsCol.get());
  await assertFails(bobBookingsCol.doc("bob_booking_1").get());
  await assertFails(
    bobBookingsCol.doc("bob_booking_1").update({
      namaPeminjam: "Hijacked",
      updatedAt: new Date(Date.now() - 1000),
    })
  );
  await assertFails(bobBookingsCol.doc("bob_booking_1").delete());
  await assertFails(
    bobBookingsCol.doc("alice_inject").set(validBookingPayload(ALICE_UID))
  );
});

test("Validation bounds & shadow update guards reject malformed or tampered payloads", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bookingsCol = aliceDb
    .collection("users")
    .doc(ALICE_UID)
    .collection("bookings");

  // Reject extra 'id' field (@DocumentId parity)
  await assertFails(
    bookingsCol
      .doc("booking_extra_id")
      .set(validBookingPayload(ALICE_UID, { id: "booking_extra_id" }))
  );

  // Reject invalid aula option
  await assertFails(
    bookingsCol
      .doc("booking_bad_aula")
      .set(validBookingPayload(ALICE_UID, { pilihanAula: "Aula Tidak Ada" }))
  );

  // Reject future timestamp
  await assertFails(
    bookingsCol
      .doc("booking_future_ts")
      .set(
        validBookingPayload(ALICE_UID, {
          createdAt: new Date(Date.now() + 60000),
          updatedAt: new Date(Date.now() + 60000),
        })
      )
  );

  // Reject immutable createdAt / userId modification on update
  await assertSucceeds(
    bookingsCol.doc("booking_immutable").set(validBookingPayload(ALICE_UID))
  );
  await assertFails(
    bookingsCol.doc("booking_immutable").update({
      createdAt: new Date(Date.now() - 500),
      updatedAt: new Date(Date.now() - 500),
    })
  );
  await assertFails(
    bookingsCol.doc("booking_immutable").update({
      userId: BOB_UID,
      updatedAt: new Date(Date.now() - 500),
    })
  );
});
