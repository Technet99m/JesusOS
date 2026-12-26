package org.jesusos.wgmanager;

import android.content.Context;
import java.util.List;
import org.jesusos.wireguard.ManagerSession;
import org.jesusos.wireguard.ProfileException;
import org.jesusos.wireguard.ProfileStore;
import org.jesusos.wireguard.StoreException;
import org.jesusos.wireguard.TunnelProfile;

final class AndroidVault implements ManagerSession.Vault {
    private final ProfileStore store;

    AndroidVault(Context context) {
        store = new ProfileStore(context);
    }

    @Override
    public List<String> ids() throws StoreException {
        return store.ids();
    }

    @Override
    public TunnelProfile load(String id) throws StoreException {
        return store.load(id);
    }

    @Override
    public void save(String id, String text) throws StoreException, ProfileException {
        store.save(id, text);
    }

    @Override
    public void remove(String id) throws StoreException {
        store.remove(id);
    }
}
