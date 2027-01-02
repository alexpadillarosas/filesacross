package com.filesacross.transfers.requests;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** LOOKS_LIKE_NUMBER. Every number here is invented. */
class DocumentNumberTest {

  @ParameterizedTest
  @ValueSource(
      strings = {
        "Passport PA1234567",
        "passport pa 1234567",
        "Passport P-A-1-2-3-4-5-6-7",
        "Licence 12345678, photo matches",
        "Licence 1234 5678",
        "Licence 12-34-56",
        "Licence 123.456.789",
        "Licence 123,456,789",
        "Licence no. 012_345",
        "Licence 12345",
        "Medicare 2123 45670 1",
        "Card 12 11 1990 5512",
        "Card 12-11-1990-55",
        "Card 12 12 12 12",
        "Card 12/11/1990/55",
        "Passport C01X00T47",
        "Passport C01 X00 T47",
        "Passport C 01 X 00 T 47",
        "Licence S12345",
        "Licence AB12C",
        "Passport ＰＡ１２３４５６７",
        "Passport ١٢٣٤٥٦٧",
        "Passport ①②③④⑤",
        "Licence 1234\u20135678",
        "Licence 1234\u22125678",
        "Licence 1234 \u2013 5678",
        "23apr19611",
        "Seen 23/4/2026, passport 1234567",
        "Seen 23/4/2026 1234567",
        "Valid 31/2/123456",
        "1234 (5678)",
        "(1234)(5678)",
        "1234;5678",
        "1234+5678",
        "1234|5678",
        "1234\u00b75678",
        "1234 & 5678",
        "1234\\5678",
        "1234, 5678",
        "1234 and 5678",
        "Medicare 2123, 4567, 0",
        "Licence 1234 AB 5678",
        "1234-AB-5678",
        "AB12 CD34",
        "Licence 12:34:56:78",
        "Licence 12.34.56",
        "Licence 12,34,56",
        "Licence 1990 5512",
        "Licence 1990-55",
        "Seen on 23 April 2026 10:30, passport 1234567",
        "Aged 16 years 1234567",
        "Order of 2019. 12345"
      })
  void finds(String text) {
    assertThat(DocumentNumber.isIn(text)).isTrue();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "Australian passport and birth certificate. Name and photo match.",
        "2 parents",
        "Both parents came, with their 2 passports",
        "She is 45, and the child is 9",
        "Children aged 12, 14 and 16",
        "Aged 12, 14, 16",
        "The child is 16yo, 16 years, 16years or 11yrs",
        "Seen on 23/4/2026",
        "Seen on 23/04/26 at 10:30",
        "Seen on 23.4.2026 and 24.4.2026",
        "Seen on 2026-04-23",
        "Seen on 23 4 2026",
        "Seen on 23 April 2026",
        "Seen on 23-Apr-2026",
        "Seen on 23Apr2026",
        "Passport valid until 04/2027",
        "Court order of 2019, valid 2019-2024",
        "100 points of ID",
        "The 2nd page, on A4",
        "Passport ending in 1234",
        "Room 3, 2nd floor",
        "Power of attorney, signed 1/2/2020 - copy certified 3/2/2020",
        "Μητέρα, δύο διαβατήρια",
        "",
        "Seen on 23 April 2026 10:30",
        "9:15 23 April 2026",
        "Seen at 10.30am, 23/4/2026",
        "Seen on 23/4/2026 10:30:15",
        "Seen on 23 4 2026 9:15",
        "Seen on 23 April 2026 10 am",
        "Seen on 23 April 2026 at 2pm",
        "Seen on 23rd April 2026 10:30",
        "Seen on April 23rd 2026",
        "Seen on April 23, 2026",
        "Seen on Apr 23 2026",
        "Seen on Friday 23 April 2026 2 parents came",
        "Both came in April 2026 2 weeks apart",
        "Court order of 2019. 2 parents came",
        "Court order of 2019 - 2 parents came",
        "(Court order of 2019) 2 parents came",
        "Court orders of 2019, 2021 and 2023",
        "Power of attorney no 12 of 2019",
        "valid 2019 - 2024",
        "valid 2019 to 2024",
        "valid 2019/2024",
        "Financial year 2019-20",
        "born in 2010. 16 years old",
        "born 2010 16 years old",
        "Born in 2010 and 2012. 2 passports",
        "She is 16 years 3 months",
        "Children of 9, 12 and 16 years, born 2017, 2014 and 2010",
        "2 parents and 3 children",
        "The 1st and 2nd page",
        "She turned 18 in 2019",
        "She turned 18. The order is from 2019. It has 3 pages, and she came at 10",
        "Passport ending in 1234, licence ending in 5678"
      })
  void allows(String text) {
    assertThat(DocumentNumber.isIn(text)).isFalse();
  }

  /** Known limits. Finding these too would refuse ordinary words. */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "Licence 1234",
        "Licence 1234 and then 5678",
        "Licence 12, 34, 56, 78",
        "Licence 12 - 34 - 56 - 78",
        "Licence 12 AB 34 CD 56",
        "Licence 1990, 2001",
        "Licence 1990 2001",
        "Licence 12:34:56",
        "Licence 12/11/90",
        "Licence 23/4/2026 5512",
        "Licence one two three four five six"
      })
  void doesNotFind(String text) {
    assertThat(DocumentNumber.isIn(text)).isFalse();
  }
}
