/*
 * Project:  NextGIS Mobile
 * Purpose:  Mobile GIS for Android.
 * Author:   Dmitry Baryshnikov (aka Bishop), bishop.dev@gmail.com
 * Author:   NikitaFeodonit, nfeodonit@yandex.com
 * Author:   Stanislav Petriakov, becomeglory@gmail.com
 * *****************************************************************************
 * Copyright (c) 2014-2019, 2021 NextGIS, info@nextgis.com
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */

package com.nextgis.mobile;

import static androidx.core.util.AtomicFileKt.writeText;

import android.app.Activity;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Handler;
import android.preference.PreferenceManager;
import android.text.TextUtils;
import android.util.Log;

import com.google.android.gms.analytics.ExceptionReporter;
import com.google.android.gms.analytics.GoogleAnalytics;
import com.google.android.gms.analytics.HitBuilders;
import com.google.android.gms.analytics.StandardExceptionParser;
import com.google.android.gms.analytics.Tracker;
import com.hypertrack.hyperlog.HyperLog;
import com.nextgis.maplib.api.ILayer;
import com.nextgis.maplib.datasource.Field;
import com.nextgis.maplib.datasource.GeoEnvelope;
import com.nextgis.maplib.map.LayerGroup;
import com.nextgis.maplib.map.MapBase;
import com.nextgis.maplib.map.VectorLayer;
import com.nextgis.maplib.service.TileServer;
import com.nextgis.maplib.util.Constants;
import com.nextgis.maplib.util.GeoConstants;
import com.nextgis.maplib.util.NGException;
import com.nextgis.maplib.util.NGWUtil;
import com.nextgis.maplib.util.NetworkUtil;
import com.nextgis.maplib.util.SettingsConstants;
import com.nextgis.maplibui.GISApplication;
import com.nextgis.maplibui.mapui.RemoteTMSLayerUI;
import com.nextgis.maplibui.mapui.TrackLayerUI;
import com.nextgis.maplibui.mapui.VectorLayerUI;
import com.nextgis.maplibui.service.TrackerService;
import com.nextgis.maplibui.util.NotificationHelper;
import com.nextgis.maplibui.util.SettingsConstantsUI;
import com.nextgis.mobile.activity.MainActivity;
import com.nextgis.mobile.activity.SettingsActivity;
import com.nextgis.mobile.util.Logger;
import com.nextgis.mobile.util.OfflineSyncIntentService;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;

import static com.nextgis.maplib.datasource.ngw.SyncAdapter.SYNC_CANCELED;
import static com.nextgis.maplib.datasource.ngw.SyncAdapter.SYNC_CHANGES;
import static com.nextgis.maplib.datasource.ngw.SyncAdapter.SYNC_FINISH;
import static com.nextgis.maplib.datasource.ngw.SyncAdapter.SYNC_START;
import static com.nextgis.maplib.util.Constants.DEBUG_MODE;
import static com.nextgis.maplib.util.Constants.TAG;
import static com.nextgis.maplib.util.GeoConstants.TMSTYPE_OSM;
import static com.nextgis.maplibui.util.NotificationHelper.createBuilder;
import static com.nextgis.mobile.datasource.SyncAdapter.NOTIFICATION_ID;
import static com.nextgis.mobile.util.AppSettingsConstants.AUTHORITY;
import static com.nextgis.mobile.util.AppSettingsConstants.KEY_PREF_APP_VERSION;
import static com.nextgis.mobile.util.AppSettingsConstants.KEY_PREF_GA;

import static io.sentry.util.FileUtils.readText;

import androidx.core.app.NotificationCompat;

import org.gdal.gdal.gdal;
import org.gdal.ogr.DataSource;
import org.gdal.ogr.Driver;
import org.gdal.ogr.Feature;
import org.gdal.ogr.Geometry;
import org.gdal.ogr.Layer;
import org.gdal.ogr.ogr;
import org.gdal.ogr.ogrConstants;
import org.gdal.osr.SpatialReference;
import org.gdal.osr.osr;

import fi.iki.elonen.NanoHTTPD;

/**
 * Main application class
 * The initial layers create here. Also upgrade db from previous version is here too.
 */
public class MainApplication extends GISApplication
{
    public static final String LAYER_OSM = "osm";
    public static final String LAYER_A = "vector_a";
    public static final String LAYER_B = "vector_b";
    public static final String LAYER_C = "vector_c";
    public static final String LAYER_TRACKS = "tracks";

    private Tracker mTracker;

    TileServer server =null;

    @Override
    public void onCreate() {
//        if (!BuildConfig.DEBUG)
//            Sentry.init(BuildConfig.SENTRY_DSN); // work if disable start
        //Sentry.captureMessage("NGM2 Sentry is init.", Sentry.SentryEventLevel.DEBUG);

        // set userAgent info
        try {
            NetworkUtil.setUserAgentPrefix(this, "NextGIS-Mobile/" + BuildConfig.VERSION_NAME,
                    TrackerService.getUid(this), BuildConfig.VERSION_CODE);
            NetworkUtil.setUserAgentPostfix(System.getProperty("http.agent"));
        } catch (Exception ex){
            Log.e(TAG, ex.getMessage());
        }

        mSharedPreferences = PreferenceManager.getDefaultSharedPreferences(this);
        if (mSharedPreferences.getBoolean("save_log", false)) {
            Logger.initialize(this);
        }

        GoogleAnalytics.getInstance(this).setAppOptOut(!mSharedPreferences.getBoolean(KEY_PREF_GA, true));
        GoogleAnalytics.getInstance(this).setDryRun(DEBUG_MODE);
        getTracker();
        setExceptionHandler();

        super.onCreate();

        updateFromOldVersion();
        NGWUtil.NGUA = "ng_mobile";
        NGWUtil.UUID = TrackerService.getUid(this);

        try {
            server = new TileServer(8080, this);
            server.start(NanoHTTPD.SOCKET_READ_TIMEOUT, false);
        } catch ( Exception ex){
            Log.e(TAG, ex.getMessage());
        }

        System.loadLibrary("gdal");
        System.loadLibrary("gdalalljni");

        gdal.AllRegister();

        ogr.RegisterAll();

        boolean hasKml = ogr.GetDriverByName("KML") != null;
        boolean hasLibKml = ogr.GetDriverByName("LIBKML") != null;

        Log.d("GDAL", "KML: " + hasKml);
        Log.d("GDAL", "LIBKML: " + hasLibKml);



        initProj(this);

        String version = gdal.VersionInfo();
        Log.d("GDAL", "GDAL version: " + version);

        try {
            org.gdal.osr.SpatialReference srs = new org.gdal.osr.SpatialReference();
            int rc = srs.ImportFromEPSG(3857);
            Log.d("GDAL", "EPSG 3857 rc=" + rc + " err=" + gdal.GetLastErrorMsg());
        } catch (Exception ex){
            Log.d("GDAL", "exception" + ex.getMessage());
            Log.d("GDAL", "exception" + " err=" + gdal.GetLastErrorMsg());
        }
    }

    public static void initProj(Context ctx) {

        try {
            File dir = new File(ctx.getFilesDir(), "proj");
            File db = new File(dir, "proj.db");

            try (InputStream in = ctx.getAssets().open("proj/proj.db")) {

                // Copy if file doesn't exist or its size has changed
                if (!db.exists() || db.length() != in.available()) {

                    if (!dir.exists() && !dir.mkdirs()) {
                        throw new IOException("Can't create PROJ directory");
                    }

                    File tmp = new File(dir, "proj.db.tmp");

                    try (OutputStream out = new FileOutputStream(tmp)) {
                        byte[] buf = new byte[64 * 1024];
                        int n;

                        while ((n = in.read(buf)) != -1) {
                            out.write(buf, 0, n);
                        }
                    }

                    if (!tmp.renameTo(db)) {
                        throw new IOException("Can't rename proj.db");
                    }
                }
            }

            // Configure PROJ
            osr.SetPROJSearchPath(dir.getAbsolutePath());
            gdal.SetConfigOption("PROJ_DATA", dir.getAbsolutePath());

            // Initialize GDAL
            gdal.AllRegister();
            gdal.UseExceptions();
            osr.UseExceptions();

        } catch (Exception ex) {
            Log.e("GDAL", "initProj", ex);
            HyperLog.e("GDAL", ex.toString());
        }
    }


private void setExceptionHandler() {
        ExceptionReporter handler = new ExceptionReporter(getTracker(), Thread.getDefaultUncaughtExceptionHandler(), this);
        StandardExceptionParser exceptionParser =
                new StandardExceptionParser(getApplicationContext(), null) {
                    @Override
                    public String getDescription(String threadName, Throwable t) {
                        return "{" + threadName + "} " + Log.getStackTraceString(t);
                    }
                };

        handler.setExceptionParser(exceptionParser);
        Thread.setDefaultUncaughtExceptionHandler(handler);
    }

    public synchronized Tracker getTracker() {
        if (mTracker == null)
            mTracker = GoogleAnalytics.getInstance(this).newTracker(R.xml.app_tracker);

        return mTracker;
    }

    @Override
    public void sendScreen(String name) {
        mTracker.setScreenName(name);
        mTracker.send(new HitBuilders.ScreenViewBuilder().build());
    }

    @Override
    public String getAccountsType() {
        return BuildConfig.nextgismobile_accounts_auth; // Constants.NGW_ACCOUNT_TYPE;
    }

    @Override
    public boolean isCollectorApplication() {
        return false;
    }

    @Override
    public MapBase getMapBase() {
        return getMap();
    }

    @Override
    public void startCreateNGWLayerSync(String lpath) {
        OfflineSyncIntentService.startActionFoo(this, lpath);
    }


    @Override
    public void sendEvent(String category, String action, String label) {
        HitBuilders.EventBuilder event = new HitBuilders.EventBuilder()
                .setCategory(category)
                .setAction(action)
                .setLabel(label);

        getTracker().send(event.build());
    }

    private void updateFromOldVersion() {
        try {
            int currentVersionCode = getPackageManager().getPackageInfo(getPackageName(), 0).versionCode;
            int savedVersionCode = mSharedPreferences.getInt(KEY_PREF_APP_VERSION, 0);

            switch (savedVersionCode) {
                case 0:
                    int source;
                    if (mSharedPreferences.contains(SettingsConstants.KEY_PREF_LOCATION_SOURCE)) {
                        try {
                            source = mSharedPreferences.getInt(SettingsConstants.KEY_PREF_LOCATION_SOURCE, 3);
                        } catch (ClassCastException e) {
                            source = 3;
                        }
                        mSharedPreferences.edit()
                                .remove(SettingsConstants.KEY_PREF_LOCATION_SOURCE)
                                .remove(SettingsConstants.KEY_PREF_LOCATION_SOURCE + "_str")
                                .putString(SettingsConstants.KEY_PREF_LOCATION_SOURCE, source + "").apply();
                    }
                    if (mSharedPreferences.contains(SettingsConstants.KEY_PREF_TRACKS_SOURCE)) {
                        try {
                            source = mSharedPreferences.getInt(SettingsConstants.KEY_PREF_TRACKS_SOURCE, 1);
                        } catch (ClassCastException e) {
                            source = 3;
                        }
                        mSharedPreferences.edit()
                                .remove(SettingsConstants.KEY_PREF_TRACKS_SOURCE)
                                .remove(SettingsConstants.KEY_PREF_TRACKS_SOURCE + "_str")
                                .putString(SettingsConstants.KEY_PREF_TRACKS_SOURCE, source + "").apply();
                    }
                case 13:
                case 14:
                case 15:
                    mSharedPreferences.edit().remove(SettingsConstantsUI.KEY_PREF_SHOW_STATUS_PANEL)
                            .remove(SettingsConstantsUI.KEY_PREF_COORD_FORMAT + "_int")
                            .remove(SettingsConstantsUI.KEY_PREF_COORD_FORMAT).apply();
                default:
                    break;
            }

//            if (savedVersionCode < 44) {
//                if (!AccountUtil.isProUser(this)) {
//                    if (isAccountManagerValid())
//                        for (final Account account : mAccountManager.getAccountsByType(getAccountsType()))
//                            setAccountAutoSyncEnabled(this, account, getAuthority(), false);
//
//                    for (int i = 0; i < mMap.getLayerCount(); i++) {
//                        ILayer layer = mMap.getLayer(i);
//                        if (layer instanceof NGWVectorLayer) {
//                            NGWVectorLayer ngwLayer = (NGWVectorLayer) layer;
//                            ngwLayer.setSyncType(Constants.SYNC_NONE);
//                            ngwLayer.save();
//                        }
//                    }
//                }
//            }

            if(savedVersionCode < currentVersionCode) {
                mSharedPreferences.edit().putInt(KEY_PREF_APP_VERSION, currentVersionCode).apply();
            }
        } catch (PackageManager.NameNotFoundException ignored) { }
    }

    public void checkTracksLayerExist()
    {
        List<ILayer> tracks = new ArrayList<>();
        LayerGroup.getLayersByType(mMap, Constants.LAYERTYPE_TRACKS, tracks);
        if (tracks.isEmpty()) {
            String trackLayerName = getString(com.nextgis.maplib.R.string.tracks);
            TrackLayerUI trackLayer =
                    new TrackLayerUI(getApplicationContext(), mMap.createLayerStorage(LAYER_TRACKS));
            trackLayer.setName(trackLayerName);
            trackLayer.setVisible(true);
            mMap.addLayer(trackLayer);
            mMap.save();
        }
    }

    @Override
    public void setPostponedLayerId(int layerId) {
        // for collector part
    }

    @Override
    public int getPostponedLayerId() {
        // for collector part
        return 0;
    }

    @Override
    public void setBordersWasApply(boolean apply) {

    }

    @Override
    public boolean getBordersWasApply() {
        return false;
    }

    @Override
    public void setPostponedExtent(GeoEnvelope geoEnvelope) {

    }

    @Override
    public GeoEnvelope getPostponedExtent() {
        return null;
    }

    @Override
    public Context getSelfContext() {
        return getApplicationContext();
    }


    @Override
    public String getAuthority()
    {
        return AUTHORITY;
    }

    @Override
    public void showSettings(String settings, int code, final Activity activity)
    {
        if(TextUtils.isEmpty(settings)) {
            settings = SettingsConstantsUI.ACTION_PREFS_GENERAL;
        }

        switch (settings) {
            case SettingsConstantsUI.ACTION_PREFS_GENERAL:
            case SettingsConstantsUI.ACTION_PREFS_LOCATION:
            case SettingsConstantsUI.ACTION_PREFS_TRACKING:
                break;
            default:
                return;
        }

        Intent intent = new Intent(this, SettingsActivity.class);
        intent.setAction(settings);
        //intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);

        if (activity != null && code != -1)
            activity.startActivityForResult(intent, code);
        else {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(intent);
        }
    }

    @Override
    protected void onFirstRun()
    {
        initBaseLayers();
    }


    public void initBaseLayers() {
        if (mMap.getLayerByPathName(LAYER_OSM) == null) {
            //add OpenStreetMap layer
            String layerName = getString(com.nextgis.maplibui.R.string.osm);
            String layerURL = SettingsConstantsUI.OSM_URL;
            final RemoteTMSLayerUI layer = new RemoteTMSLayerUI(getApplicationContext(), mMap.createLayerStorage(LAYER_OSM));
            layer.setName(layerName);
            layer.setURL(layerURL);
            layer.setTMSType(TMSTYPE_OSM);
            layer.setVisible(true);
            layer.setMinZoom(GeoConstants.DEFAULT_MIN_ZOOM);
            layer.setMaxZoom(19);

            mMap.addLayer(layer);
            mMap.moveLayer(0, layer);

            new Handler().post(new Runnable() {
                @Override
                public void run() {
                    try {
                        layer.fillFromZip(Uri.parse("android.resource://" + getPackageName() + "/" + R.raw.mapnik), null);
                    } catch (IOException | NGException | RuntimeException e) {
                        e.printStackTrace();
                    }
                }
            });
        }

        // create empty layers for first experimental editing
        List<Field> fields = new ArrayList<>(2);
        fields.add(new Field(GeoConstants.FTInteger, "FID", "FID"));
        fields.add(new Field(GeoConstants.FTString, "TEXT", "TEXT"));

        if (mMap.getLayerByPathName(LAYER_A) == null)
            mMap.addLayer(createEmptyVectorLayer(getString(R.string.points_for_edit), LAYER_A, GeoConstants.GTPoint, fields));
        if (mMap.getLayerByPathName(LAYER_B) == null)
            mMap.addLayer(createEmptyVectorLayer(getString(R.string.lines_for_edit), LAYER_B, GeoConstants.GTLineString, fields));
        if (mMap.getLayerByPathName(LAYER_C) == null)
            mMap.addLayer(createEmptyVectorLayer(getString(R.string.polygons_for_edit), LAYER_C, GeoConstants.GTPolygon, fields));

        mMap.save();
    }


    public VectorLayer createEmptyVectorLayer(
            String layerName,
            String layerPath,
            int layerType,
            List<Field> fields)
    {
        VectorLayerUI vectorLayer = new VectorLayerUI(this, mMap.createLayerStorage(layerPath));
        vectorLayer.setName(layerName);
        vectorLayer.setVisible(true);
        vectorLayer.setMinZoom(GeoConstants.DEFAULT_MIN_ZOOM);
        vectorLayer.setMaxZoom(GeoConstants.DEFAULT_MAX_ZOOM);

        vectorLayer.create(layerType, fields);
        return vectorLayer;
    }


    @Override
    public void sendNotification(
            Context context,
            String notificationType,
            String message)
    {
        final String KEY_PREF_SHOW_SYNC     = "show_sync";
        if (!PreferenceManager.getDefaultSharedPreferences(context).getBoolean(KEY_PREF_SHOW_SYNC, false))
            return;

        Intent notificationIntent = new Intent(context, MainActivity.class);
        notificationIntent.setFlags(
                Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent contentIntent = PendingIntent.getActivity(
                context, 0, notificationIntent, PendingIntent.FLAG_CANCEL_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        NotificationCompat.Builder builder = createBuilder(context, com.nextgis.maplibui.R.string.sync);
        builder.setSmallIcon(R.drawable.ic_action_sync)
                .setWhen(System.currentTimeMillis())
                .setContentIntent(contentIntent)
                .setAutoCancel(true)
                .setOngoing(false)         ;

        Bitmap largeIcon = NotificationHelper.getLargeIcon(R.drawable.ic_action_sync, context.getResources());
        switch (notificationType) {
            case SYNC_START:
                largeIcon = NotificationHelper.getLargeIcon(com.nextgis.maplibui.R.drawable.ic_next_dark, context.getResources());
                builder.setProgress(0, 0, true)
                        .setTicker(context.getString(com.nextgis.maplib.R.string.sync_started))
                        .setContentTitle(context.getString(com.nextgis.maplib.R.string.synchronization))
                        .setContentText(context.getString(com.nextgis.maplib.R.string.sync_progress));
                break;

            case SYNC_FINISH:
                largeIcon = NotificationHelper.getLargeIcon(com.nextgis.maplibui.R.drawable.ic_action_apply_dark, context.getResources());
                builder.setProgress(0, 0, false)
                        .setTicker(context.getString(com.nextgis.maplib.R.string.sync_finished))
                        .setContentTitle(context.getString(com.nextgis.maplib.R.string.synchronization))
                        .setContentText(context.getString(com.nextgis.maplib.R.string.sync_finished));
                break;

            case SYNC_CANCELED:
                largeIcon = NotificationHelper.getLargeIcon(com.nextgis.maplibui.R.drawable.ic_action_cancel_dark, context.getResources());
                builder.setProgress(0, 0, false)
                        .setTicker(context.getString(com.nextgis.maplib.R.string.sync_canceled))
                        .setContentTitle(context.getString(com.nextgis.maplib.R.string.synchronization))
                        .setContentText(context.getString(com.nextgis.maplib.R.string.sync_canceled));
                break;

            case SYNC_CHANGES:
                largeIcon = NotificationHelper.getLargeIcon(com.nextgis.maplibui.R.drawable.ic_action_warning_dark, context.getResources());
                builder.setProgress(0, 0, false)
                        .setTicker(context.getString(com.nextgis.maplib.R.string.sync_error))
                        .setContentTitle(context.getString(com.nextgis.maplib.R.string.synchronization))
                        .setStyle(new NotificationCompat.BigTextStyle()
                                .bigText(message))
                        .setContentText(message);
                break;
        }

        builder.setLargeIcon(largeIcon);
        NotificationManager notificationManager = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        notificationManager.notify(NOTIFICATION_ID, builder.build());
    }

    @Override
    public void loadGdalForLayer(int lId, String filePath) {
        server.loadGdalForLayer(lId, filePath);
    }

    @Override
    public void freeGdalForLayer(int lId) {
        server.freeGdalForLayer(lId);
    }

    @Override
    public GeoEnvelope getGeoTiffEnvelope(int layerId) {
        Double[] bounds = server.getBounds3857(layerId);
        if (bounds != null && bounds.length >3 &&
                bounds[0] != null && bounds[1] != null && bounds[2] != null && bounds[3] != null ) {
            GeoEnvelope mExtent = new GeoEnvelope();
            mExtent.setMin(bounds[0], bounds[1]);
            mExtent.setMax(bounds[2], bounds[3]);
            return mExtent;
        } else
             return null;
    }
}
