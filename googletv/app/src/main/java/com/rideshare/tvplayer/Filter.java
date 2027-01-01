package com.rideshare.tvplayer;

import java.util.regex.Pattern;

/** Which categories are shown. Edit these words to show more or less. */
class Filter {
    private static Pattern p(String s) { return Pattern.compile(s, Pattern.CASE_INSENSITIVE); }

    private static final Pattern CHOSEN = p("hindi|punjabi|bollywood");
    private static final Pattern INDIAN = p("\\bindia(n)?\\b|hindi|punjabi|^\\W*IN\\b");
    private static final Pattern SPORT = p("sport|cricket");
    private static final Pattern OTHER = p("tamil|telugu|malayalam|kannada|bengali|bangla|marathi|gujarati|urdu|english");

    static boolean wanted(String name, boolean live) {
        if (!live) return CHOSEN.matcher(name).find();
        boolean indian = INDIAN.matcher(name).find();
        if (SPORT.matcher(name).find()) return indian;
        if (CHOSEN.matcher(name).find()) return true;
        return indian && !OTHER.matcher(name).find();
    }
}
