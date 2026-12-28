package org.jesusos.contactverificationtests;

import android.Manifest;
import android.app.Activity;
import android.app.Instrumentation;
import android.content.ContentUris;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.os.UserManager;
import android.provider.ContactsContract.CommonDataKinds.Phone;
import android.provider.ContactsContract.CommonDataKinds.Photo;
import android.provider.ContactsContract.CommonDataKinds.StructuredName;
import android.provider.ContactsContract.Contacts;
import android.provider.ContactsContract.Data;
import android.provider.ContactsContract.DisplayPhoto;
import android.provider.ContactsContract.RawContacts;
import java.io.InputStream;

/** Read-only check of the address book around one Phone Use create or edit task. */
public final class ContactVerificationTests extends Instrumentation {
    private String phase;
    private String run;
    private String stage = "setup";

    @Override
    public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        if (arguments != null) {
            phase = arguments.getString("phase");
            run = arguments.getString("run");
        }
        start();
    }

    @Override
    public void onStart() {
        Bundle result = new Bundle();
        int code = Activity.RESULT_CANCELED;
        try {
            require(phase != null && phase.matches("before|after|seeded|edited"));
            require(run != null && run.matches("[0-9a-f]{32}"));
            guard();
            SharedPreferences receipt =
                    getTargetContext().getSharedPreferences("receipt", Context.MODE_PRIVATE);
            String contacts;
            if ("before".equals(phase)) {
                // A failed check must not leave an older receipt behind.
                stage = "receipt";
                require(receipt.edit().clear().commit());
                checkEmpty();
                stage = "receipt";
                require(receipt.edit().putString("empty", run).commit());
                contacts = "empty";
            } else if ("seeded".equals(phase)) {
                stage = "receipt";
                require(receipt.edit().clear().commit());
                long[] ids = checkContact(false);
                stage = "receipt";
                require(
                        receipt.edit()
                                .putString("seeded", run)
                                .putLong("contact", ids[0])
                                .putLong("raw", ids[1])
                                .commit());
                contacts = "seeded";
            } else if ("edited".equals(phase)) {
                // Proves that this installation saw the original contact for this run.
                stage = "receipt";
                require(run.equals(receipt.getString("seeded", null)));
                checkEdited(receipt);
                // Catch a second save that lands just after the first.
                SystemClock.sleep(2_000);
                checkEdited(receipt);
                contacts = "edited";
            } else {
                // Proves that this installation saw an empty address book for this run.
                stage = "receipt";
                require(run.equals(receipt.getString("empty", null)));
                checkContact(false);
                // Catch a second save that lands just after the first.
                SystemClock.sleep(2_000);
                checkContact(false);
                contacts = "exact";
            }
            result.putString("phase", phase);
            result.putString("contacts", contacts);
            result.putString("result", "PASS");
            code = Activity.RESULT_OK;
        } catch (Exception | AssertionError failure) {
            // Return only a fixed stage. Messages could contain contact data.
            result.putString("result", "FAIL");
            result.putString("failed", stage);
        }
        finish(code, result);
    }

    private void guard() throws Exception {
        Context self = getTargetContext();
        stage = "device";
        require(Build.VERSION.SDK_INT == 37 && "userdebug".equals(Build.TYPE));
        require("lineage_sdk_phone_x86_64".equals(Build.PRODUCT));
        require("emu64x".equals(Build.DEVICE));
        stage = "user";
        UserManager users = self.getSystemService(UserManager.class);
        require(users.isSystemUser() && users.isUserForeground() && users.isUserUnlocked());
        stage = "package";
        require((self.getApplicationInfo().flags & ApplicationInfo.FLAG_TEST_ONLY) != 0);
        PackageInfo info =
                self.getPackageManager()
                        .getPackageInfo(self.getPackageName(), PackageManager.GET_PERMISSIONS);
        require(info.requestedPermissions != null && info.requestedPermissions.length == 1);
        require(Manifest.permission.READ_CONTACTS.equals(info.requestedPermissions[0]));
        stage = "permission";
        require(
                self.checkSelfPermission(Manifest.permission.READ_CONTACTS)
                        == PackageManager.PERMISSION_GRANTED);
    }

    private void checkEmpty() {
        stage = "raw_contacts";
        requireCount(RawContacts.CONTENT_URI, 0);
        stage = "contacts";
        requireCount(Contacts.CONTENT_URI, 0);
        stage = "phones";
        requireCount(Phone.CONTENT_URI, 0);
        stage = "data";
        requireCount(Data.CONTENT_URI, 0);
    }

    private void checkEdited(SharedPreferences receipt) throws Exception {
        long[] ids = checkContact(true);
        stage = "identity";
        require(ids[0] == receipt.getLong("contact", -1));
        require(ids[1] == receipt.getLong("raw", -1));
    }

    /** Requires the one expected contact and returns its contact and raw contact IDs. */
    private long[] checkContact(boolean edited) throws Exception {
        Context self = getTargetContext();
        long raw;
        long contact;
        stage = "raw_contacts";
        try (Cursor c =
                query(
                        RawContacts.CONTENT_URI,
                        RawContacts._ID,
                        RawContacts.CONTACT_ID,
                        RawContacts.ACCOUNT_NAME,
                        RawContacts.ACCOUNT_TYPE,
                        RawContacts.DATA_SET,
                        RawContacts.SOURCE_ID,
                        RawContacts.DELETED)) {
            // Rows awaiting deletion count too, so a removed duplicate still fails.
            require(c.getCount() == 1 && c.moveToFirst());
            raw = c.getLong(0);
            contact = c.getLong(1);
            stage = "local";
            require(
                    Expected.local(
                            c.getString(2),
                            c.getString(3),
                            RawContacts.getLocalAccountName(self),
                            RawContacts.getLocalAccountType(self)));
            require(c.isNull(4) && c.isNull(5));
            stage = "raw_contacts";
            require(c.getInt(6) == 0);
        }
        stage = "contacts";
        try (Cursor c = query(Contacts.CONTENT_URI, Contacts._ID, Contacts.DISPLAY_NAME_PRIMARY)) {
            require(c.getCount() == 1 && c.moveToFirst());
            require(c.getLong(0) == contact);
            if (!edited) {
                stage = "name";
                require(Expected.name(c.getString(1)));
            }
        }
        stage = "phones";
        try (Cursor c = query(Phone.CONTENT_URI, Phone.RAW_CONTACT_ID, Phone.NUMBER)) {
            require(c.getCount() == 1 && c.moveToFirst());
            require(c.getLong(0) == raw);
            stage = "number";
            require(Expected.number(c.getString(1)));
        }
        stage = "data";
        int names = 0;
        int phones = 0;
        int photos = 0;
        try (Cursor c = query(Data.CONTENT_URI, Data.RAW_CONTACT_ID, Data.MIMETYPE, Data.DATA1)) {
            while (c.moveToNext()) {
                require(c.getLong(0) == raw);
                String type = c.getString(1);
                if (StructuredName.CONTENT_ITEM_TYPE.equals(type)) {
                    if (!edited) require(Expected.name(c.getString(2)));
                    names++;
                } else if (edited && Photo.CONTENT_ITEM_TYPE.equals(type)) {
                    photos++;
                } else {
                    // The task asked for nothing else.
                    require(Phone.CONTENT_ITEM_TYPE.equals(type));
                    phones++;
                }
            }
        }
        require(names == 1 && phones == 1);
        if (edited) {
            checkEditedName();
            stage = "photo";
            require(photos == 1);
            checkPhoto(contact);
        }
        return new long[] {contact, raw};
    }

    private void checkEditedName() {
        stage = "name";
        try (Cursor c =
                queryType(
                        StructuredName.CONTENT_ITEM_TYPE,
                        StructuredName.DISPLAY_NAME,
                        StructuredName.GIVEN_NAME,
                        StructuredName.MIDDLE_NAME,
                        StructuredName.FAMILY_NAME)) {
            require(c.getCount() == 1 && c.moveToFirst());
            require(
                    Expected.editedName(
                            c.getString(0), c.getString(1), c.getString(2), c.getString(3)));
        }
    }

    /** Decodes the saved thumbnail and, when there is one, the full-size photo. */
    private void checkPhoto(long contact) throws Exception {
        long photo;
        try (Cursor c =
                queryType(Photo.CONTENT_ITEM_TYPE, Photo._ID, Photo.PHOTO, Photo.PHOTO_FILE_ID)) {
            require(c.getCount() == 1 && c.moveToFirst());
            photo = c.getLong(0);
            byte[] thumbnail = c.getBlob(1);
            require(thumbnail != null && thumbnail.length > 0);
            require(BitmapFactory.decodeByteArray(thumbnail, 0, thumbnail.length) != null);
            if (!c.isNull(2)) {
                Uri file = ContentUris.withAppendedId(DisplayPhoto.CONTENT_URI, c.getLong(2));
                try (InputStream in =
                        getTargetContext().getContentResolver().openInputStream(file)) {
                    require(in != null && BitmapFactory.decodeStream(in) != null);
                }
            }
        }
        // The contact itself must show this photo.
        try (Cursor c = query(Contacts.CONTENT_URI, Contacts._ID, Contacts.PHOTO_ID)) {
            require(c.getCount() == 1 && c.moveToFirst());
            require(c.getLong(0) == contact && c.getLong(1) == photo);
        }
    }

    private void requireCount(Uri uri, int count) {
        try (Cursor c = query(uri, "_id")) {
            require(c.getCount() == count);
        }
    }

    private Cursor query(Uri uri, String... columns) {
        Cursor cursor =
                getTargetContext().getContentResolver().query(uri, columns, null, null, null);
        require(cursor != null);
        return cursor;
    }

    private Cursor queryType(String type, String... columns) {
        Cursor cursor =
                getTargetContext()
                        .getContentResolver()
                        .query(
                                Data.CONTENT_URI,
                                columns,
                                Data.MIMETYPE + "=?",
                                new String[] {type},
                                null);
        require(cursor != null);
        return cursor;
    }

    private static void require(boolean condition) {
        if (!condition) throw new AssertionError();
    }
}
