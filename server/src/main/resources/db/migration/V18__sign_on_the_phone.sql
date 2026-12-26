-- The form can also be signed on the Patient's own phone. It only adds, so the release before it works
-- with it too, but only until somebody has shown a code for a phone: that release doesn't know this
-- purpose. From then on, only this release or a newer one may run.

ALTER TABLE core.access_grant
  DROP CONSTRAINT access_grant_purpose_check,
  ADD CONSTRAINT access_grant_purpose_check CHECK (purpose IN ('SIGN_ON_TABLET', 'SIGN_ON_PHONE'));

-- As the file says it. Everything that was signed before this was signed on a tablet, and the release
-- before this one, which doesn't name the device, knows only tablets.
ALTER TABLE transfers.signed_form
  ADD COLUMN device text NOT NULL DEFAULT 'TABLET'
    CONSTRAINT signed_form_device_check CHECK (device IN ('TABLET', 'PHONE'));
