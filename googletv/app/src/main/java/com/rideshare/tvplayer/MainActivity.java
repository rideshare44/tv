package com.rideshare.tvplayer;

import android.app.Activity;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.TextUtils;
import android.util.Base64;
import android.view.*;
import android.widget.*;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.datasource.HttpDataSource;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.ui.PlayerView;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONObject;
import org.videolan.libvlc.LibVLC;
import org.videolan.libvlc.Media;
import org.videolan.libvlc.util.VLCVideoLayout;

public class MainActivity extends Activity {
    private static final int RED = 0xFFD6202A, DARK = 0xFF0D0D0F, CARD = 0xD91E2033, GREY = 0xFFB8B8C0;
    private static final int PAGE = 30;

    private interface Done { void ok(String body) throws Exception; }

    private final ExecutorService io = Executors.newFixedThreadPool(4);
    private final Handler main = new Handler(Looper.getMainLooper());
    private SharedPreferences prefs;
    private Xtream api;
    private ExoPlayer player;

    private FrameLayout root, full;
    private LinearLayout screen, body;
    private PlayerView fullView, preview;
    private TextView status;

    /** Goes up whenever the screen changes, so late replies are ignored. */
    private int generation;
    private String tab = "home";
    private boolean inEpisodes;

    private static final int VLC = 0, STANDARD = 1, OTHER = 2;

    private LibVLC libVlc;
    private org.videolan.libvlc.MediaPlayer vlc;
    private VLCVideoLayout vlcPreview, vlcFull, vlcAttached;
    private String currentUrl;
    private boolean failed;

    // live TV
    private LinearLayout channelList;
    private TextView channelName, guide;
    private final List<JSONObject> channels = new ArrayList<>();
    private int playing = -1, previewed = -1, channelRequest;
    private Runnable pendingPreview;
    private final ArrayDeque<String> fallbacks = new ArrayDeque<>();

    // movies and series
    private ImageView heroArt;
    private TextView heroTitle, heroInfo;
    private View returnFocus;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        prefs = getSharedPreferences("account", MODE_PRIVATE);

        DefaultHttpDataSource.Factory http = new DefaultHttpDataSource.Factory()
                .setAllowCrossProtocolRedirects(true);
        player = new ExoPlayer.Builder(this)
                .setMediaSourceFactory(new DefaultMediaSourceFactory(this).setDataSourceFactory(http))
                .build();
        player.addListener(new Player.Listener() {
            @Override
            public void onPlayerError(PlaybackException error) {
                if (!fallbacks.isEmpty()) {
                    start(fallbacks.poll());
                    return;
                }
                Throwable cause = error.getCause();
                String why = error.getErrorCodeName();
                if (cause instanceof HttpDataSource.InvalidResponseCodeException)
                    why += " " + ((HttpDataSource.InvalidResponseCodeException) cause).responseCode;
                showFailure(why);
            }
        });

        root = new FrameLayout(this);
        GradientDrawable backdrop = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{0xFF1B1F4A, DARK, 0xFF2A0F2E});
        root.setBackground(backdrop);
        screen = column();
        full = new FrameLayout(this);
        full.setBackgroundColor(Color.BLACK);
        full.setVisibility(View.GONE);
        fullView = new PlayerView(this);
        full.addView(fullView);
        vlcFull = new VLCVideoLayout(this);
        full.addView(vlcFull);

        libVlc = new LibVLC(this, new ArrayList<>(Arrays.asList("--network-caching=1500", "--http-reconnect")));
        vlc = new org.videolan.libvlc.MediaPlayer(libVlc);
        vlc.setEventListener(event -> {
            if (event.type != org.videolan.libvlc.MediaPlayer.Event.EncounteredError) return;
            String broken = currentUrl;
            main.post(() -> {
                if (broken == null || !broken.equals(currentUrl)) return;
                if (!fallbacks.isEmpty()) start(fallbacks.poll());
                else showFailure("VLC could not open the stream");
            });
        });
        root.addView(screen);
        root.addView(full);
        setContentView(root);

        if (prefs.contains("server")) {
            api = new Xtream(prefs.getString("server", ""), prefs.getString("user", ""), prefs.getString("pass", ""));
            showHome();
        } else {
            showLogin("");
        }
    }

    // ---------- sign in ----------

    private void showLogin(String message) {
        generation++;
        screen.removeAllViews();
        LinearLayout form = column();
        form.setGravity(Gravity.CENTER_HORIZONTAL);
        form.setPadding(dp(40), dp(40), dp(40), dp(40));
        form.addView(text("Sign in", 30, Color.WHITE));
        EditText server = field("Server URL", InputType.TYPE_TEXT_VARIATION_URI);
        EditText user = field("Username", InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        EditText pass = field("Password", InputType.TYPE_TEXT_VARIATION_PASSWORD);
        Button go = button("Sign in", null);
        TextView info = text(message, 16, GREY);
        for (View v : new View[]{server, user, pass, go}) {
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(dp(460), -2);
            p.topMargin = dp(12);
            form.addView(v, p);
        }
        form.addView(info);
        go.setOnClickListener(v -> {
            Xtream attempt = new Xtream(server.getText().toString(), user.getText().toString(), pass.getText().toString());
            if (attempt.server.isEmpty() || attempt.user.isEmpty() || attempt.pass.isEmpty()) {
                info.setText("Fill in all three boxes");
                return;
            }
            info.setText("Connecting...");
            int mine = generation;
            io.execute(() -> {
                String problem;
                try {
                    JSONObject account = new JSONObject(attempt.get("", "")).optJSONObject("user_info");
                    problem = account != null && account.optInt("auth") == 1 ? null : "Wrong username or password";
                } catch (Exception e) {
                    problem = "Could not connect. Check the server URL and your internet.";
                }
                String result = problem;
                main.post(() -> {
                    if (mine != generation) return;
                    if (result != null) {
                        info.setText(result);
                        return;
                    }
                    api = attempt;
                    prefs.edit().putString("server", api.server).putString("user", api.user)
                            .putString("pass", api.pass).apply();
                    showHome();
                });
            });
        });
        screen.addView(form);
        server.requestFocus();
    }

    // ---------- home ----------

    private void showHome() {
        screen.removeAllViews();
        LinearLayout tabs = new LinearLayout(this);
        tabs.setPadding(dp(32), dp(14), dp(32), dp(8));
        String[][] names = {{"home", "\u2302 Home"}, {"live", "Live TV"}, {"vod", "Movies"}, {"series", "Series"}};
        Button[] buttons = new Button[4];
        for (int i = 0; i < 4; i++) {
            String id = names[i][0];
            buttons[i] = button(names[i][1], v -> {
                for (Button b : buttons) b.setSelected(b == v);
                openTab(id);
            });
            tabs.addView(buttons[i], spaced());
        }
        tabs.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
        Button signOut = button("Sign out", v -> {
            prefs.edit().clear().apply();
            stop();
            showLogin("");
        });
        Button choose = button(playerLabel(), null);
        choose.setOnClickListener(v -> {
            stop();
            prefs.edit().putInt("player", (mode() + 1) % 3).apply();
            choose.setText(playerLabel());
            openTab(tab);
        });
        tabs.addView(choose, spaced());
        tabs.addView(signOut);
        screen.addView(tabs);
        status = text("", 16, GREY);
        status.setPadding(dp(32), 0, dp(32), 0);
        screen.addView(status);
        body = column();
        screen.addView(body, new LinearLayout.LayoutParams(-1, 0, 1));
        buttons[0].setSelected(true);
        buttons[0].requestFocus();
        openTab("home");
    }

    private void openTab(String id) {
        tab = id;
        generation++;
        stop();
        inEpisodes = false;
        status.setText("");
        body.removeAllViews();
        if (id.equals("home")) buildHome();
        else if (id.equals("live")) buildLive();
        else buildCinema();
    }

    private void fetch(String action, String extra, Done done) {
        int mine = generation;
        Xtream a = api;
        io.execute(() -> {
            try {
                String reply = a.get(action, extra);
                main.post(() -> {
                    if (mine != generation) return;
                    try {
                        done.ok(reply);
                    } catch (Exception e) {
                        status.setText("The server sent something unexpected");
                    }
                });
            } catch (Exception e) {
                main.post(() -> {
                    // don't show the exception: it can contain the password
                    if (mine == generation) status.setText("Could not load. Check your connection.");
                });
            }
        });
    }

    private void categories(String action, boolean live, java.util.function.Consumer<List<JSONObject>> done) {
        status.setText("Loading...");
        fetch(action, "", reply -> {
            JSONArray all = new JSONArray(reply);
            List<JSONObject> out = new ArrayList<>();
            for (int i = 0; i < all.length(); i++) {
                JSONObject c = all.getJSONObject(i);
                if (Filter.wanted(c.optString("category_name"), live)) out.add(c);
            }
            status.setText(out.isEmpty() ? "No matching categories" : "");
            done.accept(out);
        });
    }

    // ---------- live TV: categories, channel guide, preview ----------

    private void buildLive() {
        LinearLayout columns = new LinearLayout(this);
        columns.setPadding(dp(24), dp(8), dp(24), dp(16));
        LinearLayout categoryList = column();
        channelList = column();
        columns.addView(scroll(categoryList), new LinearLayout.LayoutParams(0, -1, 1.1f));
        columns.addView(scroll(channelList), new LinearLayout.LayoutParams(0, -1, 1.5f));

        LinearLayout side = column();
        side.setPadding(dp(16), 0, 0, 0);
        FrameLayout box = new FrameLayout(this);
        box.setBackgroundColor(Color.BLACK);
        preview = new PlayerView(this);
        preview.setUseController(false);
        preview.setFocusable(false);
        preview.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        vlcPreview = new VLCVideoLayout(this);
        if (mode() == VLC) {
            box.addView(vlcPreview);
        } else {
            preview.setPlayer(player);
            box.addView(preview);
        }
        side.addView(box, new LinearLayout.LayoutParams(-1, dp(210)));
        channelName = text("", 22, Color.WHITE);
        channelName.setPadding(0, dp(10), 0, dp(6));
        guide = text("Highlight a channel for a preview. Press OK for full screen.", 15, GREY);
        side.addView(channelName);
        side.addView(guide);
        columns.addView(side, new LinearLayout.LayoutParams(0, -1, 1.6f));
        body.addView(columns);

        categories("get_live_categories", true, list -> {
            for (JSONObject c : list) {
                Button b = listButton(c.optString("category_name"));
                b.setOnClickListener(v -> {
                    for (int i = 0; i < categoryList.getChildCount(); i++)
                        categoryList.getChildAt(i).setSelected(categoryList.getChildAt(i) == v);
                    loadChannels(c.optString("category_id"));
                });
                categoryList.addView(b);
            }
            if (categoryList.getChildCount() > 0) categoryList.getChildAt(0).performClick();
        });
    }

    private void loadChannels(String categoryId) {
        int mine = ++channelRequest;
        channels.clear();
        channelList.removeAllViews();
        playing = previewed = -1;
        status.setText("Loading...");
        fetch("get_live_streams", "&category_id=" + android.net.Uri.encode(categoryId), reply -> {
            if (mine != channelRequest) return;
            JSONArray all = new JSONArray(reply);
            for (int i = 0; i < all.length(); i++) channels.add(all.getJSONObject(i));
            status.setText(channels.isEmpty() ? "No channels here" : "");
            addChannels(0);
        });
    }

    /** Adds channels a page at a time so big categories stay quick. */
    private void addChannels(int from) {
        int end = Math.min(channels.size(), from + 60);
        for (int i = from; i < end; i++) {
            int index = i;
            Button b = listButton((i + 1) + "  " + channels.get(i).optString("name"));
            b.setOnClickListener(v -> {
                if (mode() == OTHER) {
                    openExternal(api.stream("live", channels.get(index).optString("stream_id"), "ts"),
                            channels.get(index).optString("name"));
                    return;
                }
                if (previewed != index) tune(index);
                openFull();
            });
            b.setOnFocusChangeListener((v, focused) -> {
                if (pendingPreview != null) main.removeCallbacks(pendingPreview);
                if (!focused || previewed == index) return;
                int request = channelRequest, screenNow = generation;
                pendingPreview = () -> {
                    if (request == channelRequest && screenNow == generation) tune(index);
                };
                main.postDelayed(pendingPreview, 700);
            });
            channelList.addView(b);
        }
        if (end < channels.size()) {
            Button more = listButton("More channels");
            more.setOnClickListener(v -> {
                channelList.removeView(more);
                addChannels(end);
                channelList.getChildAt(end).requestFocus();
            });
            channelList.addView(more);
        }
    }

    private void tune(int index) {
        if (index < 0 || index >= channels.size()) return;
        playing = previewed = index;
        JSONObject c = channels.get(index);
        String id = c.optString("stream_id");
        channelName.setText(c.optString("name"));
        guide.setText("Loading guide...");
        fallbacks.clear();
        fallbacks.add(api.stream("live", id, "m3u8"));
        // some providers leave out "/live" and the file ending
        fallbacks.add(api.server + "/" + android.net.Uri.encode(api.user) + "/"
                + android.net.Uri.encode(api.pass) + "/" + android.net.Uri.encode(id));
        start(api.stream("live", id, "ts"));
        fetch("get_short_epg", "&stream_id=" + android.net.Uri.encode(id) + "&limit=5", reply -> {
            if (previewed != index) return;
            JSONArray list = new JSONObject(reply).optJSONArray("epg_listings");
            StringBuilder out = new StringBuilder();
            SimpleDateFormat time = new SimpleDateFormat("h:mm a", Locale.getDefault());
            for (int i = 0; list != null && i < list.length(); i++) {
                JSONObject e = list.getJSONObject(i);
                long at = e.optLong("start_timestamp") * 1000;
                if (at > 0) out.append(time.format(new Date(at))).append("  ");
                out.append(decode(e.optString("title"))).append('\n');
            }
            if (failed) return;
            guide.setText(out.length() == 0 ? "No guide for this channel" : out.toString());
        });
    }

    private static String decode(String s) {
        try {
            return new String(Base64.decode(s, Base64.DEFAULT), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return s;
        }
    }

    // ---------- home: recently watched and newly added ----------

    private void buildHome() {
        LinearLayout rows = addHero();
        LinearLayout watched = addRow(rows, "Recently watched");
        try {
            JSONArray recent = new JSONArray(prefs.getString("recent", "[]"));
            for (int i = 0; i < recent.length(); i++) {
                JSONObject item = recent.getJSONObject(i);
                addCard(watched, item, item.optBoolean("film"), () -> { });
            }
        } catch (org.json.JSONException ignored) {
            // start with an empty history
        }
        if (watched.getChildCount() == 0) watched.addView(text("Nothing watched yet", 15, GREY));
        latest(addRow(rows, "New movies"), true);
        latest(addRow(rows, "New TV shows"), false);
    }

    /** The newest 30 titles across the chosen categories, gathered in the background. */
    private void latest(LinearLayout cards, boolean films) {
        TextView loading = text("Loading...", 15, GREY);
        cards.addView(loading);
        String field = films ? "added" : "last_modified";
        int mine = generation;
        Xtream a = api;
        io.execute(() -> {
            List<JSONObject> newest = new ArrayList<>();
            try {
                JSONArray cats = new JSONArray(a.get(films ? "get_vod_categories" : "get_series_categories", ""));
                for (int i = 0; i < cats.length() && mine == generation; i++) {
                    JSONObject c = cats.getJSONObject(i);
                    if (!Filter.wanted(c.optString("category_name"), false)) continue;
                    JSONArray all = new JSONArray(a.get(films ? "get_vod_streams" : "get_series",
                            "&category_id=" + android.net.Uri.encode(c.optString("category_id"))));
                    for (int n = 0; n < all.length(); n++) newest.add(all.getJSONObject(n));
                    newest.sort((x, y) -> Long.compare(y.optLong(field), x.optLong(field)));
                    if (newest.size() > 30) newest.subList(30, newest.size()).clear();
                }
            } catch (Exception ignored) {
                // show whatever was gathered
            }
            main.post(() -> {
                if (mine != generation) return;
                cards.removeView(loading);
                for (JSONObject item : newest) addCard(cards, item, films, () -> { });
                if (newest.isEmpty()) cards.addView(text("Nothing found", 15, GREY));
            });
        });
    }

    private void remember(JSONObject item, boolean films) {
        try {
            String key = films ? "stream_id" : "series_id";
            JSONObject entry = new JSONObject(item.toString()).put("film", films);
            JSONArray old = new JSONArray(prefs.getString("recent", "[]"));
            JSONArray list = new JSONArray().put(entry);
            for (int i = 0; i < old.length() && list.length() < 20; i++) {
                JSONObject o = old.getJSONObject(i);
                if (o.optBoolean("film") != films || !o.optString(key).equals(item.optString(key))) list.put(o);
            }
            prefs.edit().putString("recent", list.toString()).apply();
        } catch (org.json.JSONException ignored) {
            // history is optional
        }
    }

    private LinearLayout addHero() {
        FrameLayout hero = new FrameLayout(this);
        heroArt = new ImageView(this);
        heroArt.setScaleType(ImageView.ScaleType.CENTER_CROP);
        heroArt.setAlpha(0.45f);
        hero.addView(heroArt, new FrameLayout.LayoutParams(dp(420), -1, Gravity.END));
        LinearLayout words = column();
        words.setGravity(Gravity.BOTTOM);
        words.setPadding(dp(32), 0, dp(32), dp(12));
        heroTitle = text("", 34, Color.WHITE);
        heroTitle.setMaxLines(2);
        heroInfo = text("", 16, GREY);
        words.addView(heroTitle);
        words.addView(heroInfo);
        hero.addView(words, new FrameLayout.LayoutParams(dp(560), -1));
        body.addView(hero, new LinearLayout.LayoutParams(-1, dp(190)));

        LinearLayout rows = column();
        body.addView(scroll(rows), new LinearLayout.LayoutParams(-1, 0, 1));

        return rows;
    }

    // ---------- movies and series: cinema layout ----------

    private void buildCinema() {
        boolean films = tab.equals("vod");
        LinearLayout rows = addHero();

        categories(films ? "get_vod_categories" : "get_series_categories", false, list -> {
            List<Runnable> loaders = new ArrayList<>();
            for (int r = 0; r < list.size(); r++) {
                JSONObject c = list.get(r);
                int row = r;
                LinearLayout cards = addRow(rows, c.optString("category_name"));
                boolean[] loaded = {false};
                loaders.add(() -> {
                    if (loaded[0]) return;
                    loaded[0] = true;
                    fetch(films ? "get_vod_streams" : "get_series",
                            "&category_id=" + android.net.Uri.encode(c.optString("category_id")), reply -> {
                        JSONArray all = new JSONArray(reply);
                        addPosters(cards, all, films, 0, () -> {
                            for (int n = row + 1; n < Math.min(row + 3, loaders.size()); n++) loaders.get(n).run();
                        });
                    });
                });
            }
            for (int i = 0; i < Math.min(3, loaders.size()); i++) loaders.get(i).run();
        });
    }

    private LinearLayout addRow(LinearLayout rows, String title) {
        TextView t = text(title, 20, Color.WHITE);
        t.setPadding(dp(32), dp(12), 0, dp(4));
        rows.addView(t);
        HorizontalScrollView h = new HorizontalScrollView(this);
        h.setHorizontalScrollBarEnabled(false);
        LinearLayout cards = new LinearLayout(this);
        cards.setPadding(dp(32), dp(4), dp(32), dp(4));
        h.addView(cards);
        rows.addView(h, new LinearLayout.LayoutParams(-1, dp(188)));
        return cards;
    }

    private void addPosters(LinearLayout cards, JSONArray all, boolean films, int from, Runnable onRowFocus) {
        int end = Math.min(all.length(), from + PAGE);
        for (int i = from; i < end; i++) {
            JSONObject item = all.optJSONObject(i);
            if (item != null) addCard(cards, item, films, onRowFocus);
        }
        if (end < all.length()) {
            Button more = button("More", null);
            more.setOnClickListener(v -> {
                cards.removeView(more);
                int first = cards.getChildCount();
                addPosters(cards, all, films, end, onRowFocus);
                if (first < cards.getChildCount()) cards.getChildAt(first).requestFocus();
            });
            cards.addView(more, new LinearLayout.LayoutParams(dp(110), dp(176)));
        }
    }

    private void addCard(LinearLayout cards, JSONObject item, boolean films, Runnable onFocus) {
        String name = item.optString("name");
        String art = item.optString(films ? "stream_icon" : "cover");
        View card = poster(name, art);
        card.setOnFocusChangeListener((v, focused) -> {
            if (!focused) return;
            showHero(name, art, item);
            onFocus.run();
        });
        card.setOnClickListener(v -> {
            if (films) {
                returnFocus = v;
                remember(item, true);
                watch(api.stream("movie", item.optString("stream_id"),
                        item.optString("container_extension", "mp4")), name);
            } else {
                showEpisodes(item);
            }
        });
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(dp(120), dp(176));
        p.rightMargin = dp(10);
        cards.addView(card, p);
    }

    private View poster(String name, String art) {
        FrameLayout card = new FrameLayout(this);
        card.setFocusable(true);
        card.setClickable(true);
        card.setBackground(states(CARD, CARD));
        card.setPadding(dp(3), dp(3), dp(3), dp(3));
        ImageView image = new ImageView(this);
        image.setScaleType(ImageView.ScaleType.CENTER_CROP);
        Images.load(image, art);
        card.addView(image, new FrameLayout.LayoutParams(-1, -1));
        TextView label = text(name, 13, Color.WHITE);
        label.setSingleLine(true);
        label.setEllipsize(TextUtils.TruncateAt.END);
        label.setBackgroundColor(0xCC000000);
        label.setPadding(dp(6), dp(4), dp(6), dp(4));
        card.addView(label, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        return card;
    }

    private void showHero(String name, String art, JSONObject item) {
        heroTitle.setText(name);
        String rating = item.optString("rating");
        String plot = item.optString("plot");
        String info = rating.isEmpty() || rating.equals("0") || rating.equals("null") ? "" : "Rating " + rating;
        if (!plot.isEmpty() && !plot.equals("null"))
            info += (info.isEmpty() ? "" : "\n") + (plot.length() > 180 ? plot.substring(0, 180) + "..." : plot);
        heroInfo.setText(info);
        Images.load(heroArt, art);
    }

    private void showEpisodes(JSONObject series) {
        String seriesId = series.optString("series_id"), show = series.optString("name");
        status.setText("Loading episodes...");
        fetch("get_series_info", "&series_id=" + android.net.Uri.encode(seriesId), reply -> {
            status.setText("");
            JSONObject seasons = new JSONObject(reply).optJSONObject("episodes");
            if (seasons == null || seasons.length() == 0) {
                status.setText("No episodes found");
                return;
            }
            generation++;
            inEpisodes = true;
            body.removeAllViews();
            LinearLayout list = column();
            list.setPadding(dp(32), dp(8), dp(32), dp(16));
            TextView title = text(show, 30, Color.WHITE);
            body.addView(title);
            title.setPadding(dp(32), 0, 0, 0);
            body.addView(scroll(list));
            list.addView(listButton("Back"));
            list.getChildAt(0).setOnClickListener(v -> openTab(tab));
            for (Iterator<String> keys = seasons.keys(); keys.hasNext(); ) {
                String season = keys.next();
                JSONArray episodes = seasons.getJSONArray(season);
                for (int i = 0; i < episodes.length(); i++) {
                    JSONObject e = episodes.getJSONObject(i);
                    Button b = listButton("Season " + season + "  Episode " + e.optString("episode_num")
                            + "  " + e.optString("title"));
                    b.setOnClickListener(v -> {
                        returnFocus = v;
                        remember(series, false);
                        watch(api.stream("series", e.optString("id"), e.optString("container_extension", "mp4")),
                                show);
                    });
                    list.addView(b);
                }
            }
            list.getChildAt(0).requestFocus();
        });
    }

    // ---------- playback ----------

    private int mode() {
        return prefs.getInt("player", VLC);
    }

    private void showFailure(String why) {
        failed = true;
        toast("This video failed to play (" + why + ")");
        if (tab.equals("live") && guide != null) guide.setText("Could not play this channel\n" + why);
    }

    private void attachVlc(VLCVideoLayout target) {
        if (vlcAttached == target) return;
        if (vlcAttached != null) vlc.detachViews();
        vlcAttached = target;
        if (target != null) vlc.attachViews(target, null, false, false);
    }

    /** Moves VLC between the preview and full screen by reopening the stream. */
    private void moveVlc(VLCVideoLayout target) {
        vlc.stop();
        attachVlc(target);
        if (currentUrl != null) start(currentUrl);
    }

    private String playerLabel() {
        return new String[]{"Player: VLC", "Player: Standard", "Player: Other app"}[mode()];
    }

    private void watch(String url, String title) {
        if (mode() == OTHER) {
            openExternal(url, title);
            return;
        }
        fallbacks.clear();
        openFull();
        start(url);
    }

    /** Hands the video to VLC or another installed player. */
    private void openExternal(String url, String title) {
        stop();
        android.content.Intent view = new android.content.Intent(android.content.Intent.ACTION_VIEW)
                .setDataAndType(android.net.Uri.parse(url), "video/*")
                .putExtra("title", title);
        try {
            startActivity(android.content.Intent.createChooser(view, "Play with"));
        } catch (android.content.ActivityNotFoundException e) {
            toast("No video player found. Install VLC from the Play Store.");
        }
    }

    private void start(String url) {
        currentUrl = url;
        failed = false;
        if (mode() == VLC) {
            attachVlc(full.getVisibility() == View.VISIBLE ? vlcFull : vlcPreview);
            Media media = new Media(libVlc, android.net.Uri.parse(url));
            media.setHWDecoderEnabled(true, false);
            vlc.setMedia(media);
            media.release();
            vlc.play();
            return;
        }
        player.setMediaItem(MediaItem.fromUri(url));
        player.prepare();
        player.play();
    }

    private void stop() {
        if (pendingPreview != null) main.removeCallbacks(pendingPreview);
        fallbacks.clear();
        playing = previewed = -1;
        currentUrl = null;
        vlc.stop();
        attachVlc(null);
        player.stop();
        player.clearMediaItems();
    }

    private void openFull() {
        boolean live = tab.equals("live");
        if (live) returnFocus = getCurrentFocus();
        full.setVisibility(View.VISIBLE);
        screen.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        boolean useVlc = mode() == VLC;
        fullView.setVisibility(useVlc ? View.GONE : View.VISIBLE);
        vlcFull.setVisibility(useVlc ? View.VISIBLE : View.GONE);
        if (useVlc) {
            if (live) moveVlc(vlcFull);
            full.setFocusable(true);
            full.requestFocus();
            return;
        }
        if (live) PlayerView.switchTargetView(player, preview, fullView);
        else fullView.setPlayer(player);
        fullView.setUseController(!live);
        fullView.requestFocus();
    }

    private void closeFull() {
        full.setVisibility(View.GONE);
        screen.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        if (tab.equals("live")) {
            if (mode() == VLC) moveVlc(vlcPreview);
            else PlayerView.switchTargetView(player, fullView, preview);
            View target = playing >= 0 && playing < channelList.getChildCount()
                    ? channelList.getChildAt(playing) : returnFocus;
            if (target != null) target.requestFocus();
        } else {
            stop();
            fullView.setPlayer(null);
            if (returnFocus != null) returnFocus.requestFocus();
        }
    }

    /** Remote buttons for movies and episodes playing in VLC. */
    private void vlcKey(int key) {
        if (key == KeyEvent.KEYCODE_DPAD_CENTER || key == KeyEvent.KEYCODE_ENTER
                || key == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) {
            if (vlc.isPlaying()) vlc.pause();
            else vlc.play();
            return;
        }
        int step = key == KeyEvent.KEYCODE_DPAD_RIGHT || key == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD ? 30000
                : key == KeyEvent.KEYCODE_DPAD_LEFT || key == KeyEvent.KEYCODE_MEDIA_REWIND ? -30000 : 0;
        if (step == 0 || vlc.getLength() <= 0) return;
        long to = Math.max(0, Math.min(vlc.getLength() - 1000, vlc.getTime() + step));
        vlc.setTime(to);
        toast((to / 60000) + " of " + (vlc.getLength() / 60000) + " min");
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        if (full.getVisibility() == View.VISIBLE) {
            int key = e.getKeyCode();
            if (key == KeyEvent.KEYCODE_BACK) {
                if (e.getAction() == KeyEvent.ACTION_UP) closeFull();
                return true;
            }
            if (tab.equals("live")) {
                int step = key == KeyEvent.KEYCODE_DPAD_UP || key == KeyEvent.KEYCODE_CHANNEL_UP ? 1
                        : key == KeyEvent.KEYCODE_DPAD_DOWN || key == KeyEvent.KEYCODE_CHANNEL_DOWN ? -1 : 0;
                if (step != 0) {
                    if (e.getAction() == KeyEvent.ACTION_DOWN && !channels.isEmpty()) {
                        tune((playing + step + channels.size()) % channels.size());
                        toast(channels.get(playing).optString("name"));
                    }
                    return true;
                }
            } else if (mode() == VLC) {
                if (key == KeyEvent.KEYCODE_VOLUME_UP || key == KeyEvent.KEYCODE_VOLUME_DOWN
                        || key == KeyEvent.KEYCODE_VOLUME_MUTE) return super.dispatchKeyEvent(e);
                if (e.getAction() == KeyEvent.ACTION_DOWN) vlcKey(key);
                return true;
            } else if (fullView.dispatchKeyEvent(e)) {
                return true;
            }
        }
        if (inEpisodes && e.getKeyCode() == KeyEvent.KEYCODE_BACK) {
            if (e.getAction() == KeyEvent.ACTION_UP) openTab(tab);
            return true;
        }
        return super.dispatchKeyEvent(e);
    }

    @Override
    protected void onStop() {
        super.onStop();
        player.pause();
        if (vlc.isPlaying()) vlc.pause();
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (player != null && player.getMediaItemCount() > 0) player.play();
        if (vlc != null && mode() == VLC && currentUrl != null) vlc.play();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        player.release();
        vlc.release();
        libVlc.release();
        io.shutdownNow();
    }

    // ---------- small view helpers ----------

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private LinearLayout column() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    private ScrollView scroll(View child) {
        ScrollView s = new ScrollView(this);
        s.setVerticalScrollBarEnabled(false);
        s.addView(child);
        return s;
    }

    private TextView text(String value, int size, int color) {
        TextView t = new TextView(this);
        t.setText(value);
        t.setTextSize(size);
        t.setTextColor(color);
        return t;
    }

    private GradientDrawable box(int color, int border) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(8));
        d.setStroke(dp(3), border);
        return d;
    }

    private StateListDrawable states(int normal, int selected) {
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[]{android.R.attr.state_focused}, box(0xFF3A3A42, Color.WHITE));
        s.addState(new int[]{android.R.attr.state_selected}, box(RED, RED));
        s.addState(new int[]{}, box(normal, normal));
        return s;
    }

    private Button button(String label, View.OnClickListener click) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextColor(Color.WHITE);
        b.setBackground(states(CARD, RED));
        b.setStateListAnimator(null);
        b.setPadding(dp(18), dp(6), dp(18), dp(6));
        if (click != null) b.setOnClickListener(click);
        return b;
    }

    private Button listButton(String label) {
        Button b = button(label, null);
        b.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        b.setSingleLine(true);
        b.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.setMargins(0, 0, dp(8), dp(6));
        b.setLayoutParams(p);
        return b;
    }

    private LinearLayout.LayoutParams spaced() {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-2, -2);
        p.rightMargin = dp(10);
        return p;
    }

    private EditText field(String hint, int type) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setSingleLine(true);
        e.setInputType(InputType.TYPE_CLASS_TEXT | type);
        e.setTextColor(Color.WHITE);
        e.setHintTextColor(GREY);
        e.setBackground(states(CARD, CARD));
        e.setPadding(dp(14), dp(12), dp(14), dp(12));
        return e;
    }
}
