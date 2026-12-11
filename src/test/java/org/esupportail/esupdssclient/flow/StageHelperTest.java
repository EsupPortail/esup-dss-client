package org.esupportail.esupdssclient.flow;

import org.junit.Before;
import org.junit.After;
import org.junit.Test;

import java.util.ResourceBundle;

import static org.junit.Assert.assertEquals;

public class StageHelperTest {

	private ResourceBundle previousBundle;
    private String previousTitle;
	private StageHelper sh;
	private static final String KEY_EXISTS = "key.exists";
	private static final String KEY_DOES_NOT_EXISTS = "key.does.not.exist";

	@Before
	public void init() {
        sh = StageHelper.getInstance();
        previousBundle = sh.getBundle();
        previousTitle = sh.getTitle();
        sh.setBundle(new java.util.ListResourceBundle() {
            @Override protected Object[][] getContents() {
                return new Object[][]{{KEY_EXISTS, "ok"}};
            }
        });
	}

    @After
    public void restoreSingleton() {
        sh.setBundle(previousBundle);
        sh.setTitle(previousTitle);
    }

	@Test
	public void testApplicationNameIsNull() {
		sh.setTitle(null, KEY_EXISTS);
		assertEquals("ok", sh.getTitle());
		
	}

	@Test
	public void testTitleIsNull() {
		sh.setTitle("Fake Company", null);
		assertEquals("Fake Company", sh.getTitle());
	}

	@Test
	public void testKeyNotFound() {
		sh.setTitle("Fake Company", KEY_DOES_NOT_EXISTS);
		assertEquals("Fake Company", sh.getTitle());
	}

	@Test
	public void testOk() {
		sh.setTitle("Fake Company", KEY_EXISTS);
		assertEquals("Fake Company - ok", sh.getTitle());
	}

}
